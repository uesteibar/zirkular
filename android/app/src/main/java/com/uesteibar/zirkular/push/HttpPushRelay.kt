package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** `POST {relay}/register {"token"}` → `{"endpoint"}`: the https address the server sends this phone's pushes to. */
class HttpPushRelay(private val http: OkHttpClient, relayUrl: String) : PushRelay {
    private val base = relayUrl.trim().trimEnd('/')

    override suspend fun register(token: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$base/register")
            .post(ZkJson.encodeToString(Body.serializer(), Body(token)).toRequestBody(JSON))
            .build()
        val (code, text) = try {
            http.newCall(request).execute().use { it.code to it.body.string() }
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        if (code !in 200..299) throw ApiException(code, RELAY_ERROR, "The push relay answered $code.")
        runCatching { ZkJson.decodeFromString(Answer.serializer(), text).endpoint }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: throw ApiException(code, RELAY_ERROR, "The push relay sent no endpoint.")
    }

    @Serializable
    private data class Body(val token: String) {
        override fun toString() = "Body(token=…)"
    }

    @Serializable
    private data class Answer(val endpoint: String = "")

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val RELAY_ERROR = "push_relay"
    }
}
