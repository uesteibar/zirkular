package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.connect.PLATFORM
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

    private suspend fun session(server: String, request: Request): DeviceSession {
        val body = ZkJson.decodeFromString(SessionBody.serializer(), call(request, signedIn = null))
        return DeviceSession(Credentials(server, body.token), body.device, body.member)
    }

    private fun <T> post(url: String, body: T, serializer: KSerializer<T>): Request =
        Request.Builder().url(url).post(json(ZkJson.encodeToString(serializer, body))).build()

    private suspend fun signedIn(credentials: Credentials, builder: Request.Builder): String =
        call(builder.header("Authorization", "Bearer ${credentials.token}").build(), credentials)

    private suspend fun call(request: Request, signedIn: Credentials?): String {
        val response = try {
            http.newCall(request.newBuilder().header("Accept", "application/json").build()).await()
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        response.use {
            val text = it.body.string()
            if (it.isSuccessful) return text
            val error = runCatching { ZkJson.decodeFromString(ErrorBody.serializer(), text).error }.getOrNull()
            if (signedIn != null && it.code == 401) onUnauthorized(signedIn)
            throw ApiException(it.code, error?.code.orEmpty(), error?.message?.ifBlank { null } ?: "The server answered ${it.code}.")
        }
    }

    private fun json(text: String): RequestBody = text.toRequestBody(JSON)

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/** Runs the call without blocking a thread, cancelling it with the coroutine. */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
