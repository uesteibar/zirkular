package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.connect.PLATFORM
import com.uesteibar.zirkular.replica.Snapshot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** JSON as the server writes it: snake_case names, extra fields ignored. */
val ZkJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Zirkular's REST API for the phone. Signed-in calls send the device token as
 * `Authorization: Bearer zkd_…`; when one of them answers 401 the token is no longer good,
 * and [onUnauthorized] runs with the credentials that failed before the error is thrown.
 */
class ZirkularApi(
    private val http: OkHttpClient,
    private val onUnauthorized: (Credentials) -> Unit = {},
) {
    /** Trades a one-time code from the web's "Connect a phone" for a device token. */
    suspend fun pair(server: String, code: String, name: String, platform: String = PLATFORM): DeviceSession =
        session(server, post("$server/api/devices/pair", PairBody(code, name, platform), PairBody.serializer()))

    /** Trades an email and password for a device token, without opening a browser session. */
    suspend fun login(server: String, email: String, password: String, name: String, platform: String = PLATFORM): DeviceSession =
        session(server, post("$server/api/devices/login", LoginBody(email, password, name, platform), LoginBody.serializer()))

    /** Who this device signs in as. */
    suspend fun me(credentials: Credentials): Member =
        ZkJson.decodeFromString(Member.serializer(), signedIn(credentials, Request.Builder().url("${credentials.server}/api/me").get()))

    /** Revokes this device's token on the server. */
    suspend fun signOut(credentials: Credentials) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/devices/current").delete())
    }

    /** Full viewer-filtered replica snapshot (`GET /api/snapshot`). */
    suspend fun snapshot(credentials: Credentials): Snapshot =
        ZkJson.decodeFromString(
            Snapshot.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/snapshot").get()),
        )

    /** One issue with its comments, requests, attachments and full history (`GET /api/issues/{key}`). */
    suspend fun issueDetail(credentials: Credentials, key: String): IssueDetail =
        ZkJson.decodeFromString(
            IssueDetail.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/issues/${pathPart(key)}").get()),
        )

    private fun pathPart(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private suspend fun session(server: String, request: Request): DeviceSession {
        val body = ZkJson.decodeFromString(SessionBody.serializer(), call(request, signedIn = null))
        return DeviceSession(Credentials(server, body.token), body.device, body.member)
    }

    private fun <T> post(url: String, body: T, serializer: KSerializer<T>): Request =
        Request.Builder().url(url).post(json(ZkJson.encodeToString(serializer, body))).build()

    private suspend fun signedIn(credentials: Credentials, builder: Request.Builder): String =
        call(builder.header("Authorization", "Bearer ${credentials.token}").build(), credentials)

    private suspend fun call(request: Request, signedIn: Credentials?): String {
        val answer = try {
            http.newCall(request.newBuilder().header("Accept", "application/json").build()).await()
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        if (answer.isSuccessful) return answer.text
        val error = runCatching { ZkJson.decodeFromString(ErrorBody.serializer(), answer.text).error }.getOrNull()
        if (signedIn != null && answer.code == 401) onUnauthorized(signedIn)
        throw ApiException(answer.code, error?.code.orEmpty(), error?.message?.ifBlank { null } ?: "The server answered ${answer.code}.")
    }

    private fun json(text: String): RequestBody = text.toRequestBody(JSON)

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/** A status and body, read in full. */
private class Answer(val code: Int, val text: String) {
    val isSuccessful: Boolean get() = code in 200..299
}

/**
 * Runs the call on OkHttp's threads, cancelling it with the coroutine. The body is read there too:
 * it can arrive after the headers, and reading it on the caller's thread would block it (Main, on Android).
 */
private suspend fun Call.await(): Answer = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            val answer = try {
                response.use { Answer(it.code, it.body.string()) }
            } catch (e: IOException) {
                cont.resumeWithException(e)
                return
            }
            cont.resume(answer)
        }

        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
