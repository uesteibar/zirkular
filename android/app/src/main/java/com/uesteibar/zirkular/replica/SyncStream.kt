package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.ErrorBody
import com.uesteibar.zirkular.api.SERVER_UNREACHABLE
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.isGatewayAnswer
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Messages yielded by the server-sent events sync stream. */
sealed interface StreamItem {
    /** The HTTP 200 stream opened and is ready for events. */
    data object Opened : StreamItem

    /** One or more decoded log events delivered in order (replays are batched up to 500). */
    data class Events(val events: List<LogEvent>) : StreamItem

    /** What agents do now: the whole set each time. It is no part of the log and moves no cursor. */
    data class Activities(val all: List<AgentActivity>) : StreamItem

    /** A `data:` frame could not be decoded as a [LogEvent]: treat like an unknown kind. */
    data class Malformed(val raw: String, val cause: Throwable) : StreamItem
}

interface SyncStream {
    /**
     * Follows `GET /api/sync?after=<after>&activity=1` until the server closes the stream, a network/HTTP
     * error occurs, or the collector cancels. Throws [ApiException] (calling `onUnauthorized` on
     * 401) or [UnreachableException].
     */
    fun follow(credentials: Credentials, after: Long): Flow<StreamItem>
}

private sealed interface ParsedItem {
    data class Event(val event: LogEvent) : ParsedItem
    data class Other(val item: StreamItem) : ParsedItem
}

/** One message of the stream. Null for one this version does not know: it is no log event, so nothing is missed. */
private fun parsed(event: String, data: String): ParsedItem? = when (event) {
    LOG_EVENT -> try {
        ParsedItem.Event(ZkJson.decodeFromString(LogEvent.serializer(), data))
    } catch (e: Throwable) {
        ParsedItem.Other(StreamItem.Malformed(data, e))
    }
    ACTIVITY_EVENT -> runCatching { ZkJson.decodeFromString(AgentActivities.serializer(), data) }.getOrNull()
        ?.let { ParsedItem.Other(StreamItem.Activities(it.activities)) }
    else -> null
}

/** The type of a message that names none. */
private const val LOG_EVENT = "message"
private const val ACTIVITY_EVENT = "activity"

/**
 * Hand-parsed SSE over the app's shared OkHttpClient. The client's 30 s read timeout paired with
 * the server's 15 s `: keep-alive` comments detects silent socket drops without a new dependency.
 */
class OkHttpSyncStream(
    private val http: OkHttpClient,
    private val onUnauthorized: (Credentials) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SyncStream {
    override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = channelFlow {
        val request = Request.Builder()
            .url("${credentials.server}/api/sync?after=${after.coerceAtLeast(0)}&activity=1")
            .header("Authorization", "Bearer ${credentials.token}")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        val call = http.newCall(request)
        val response = try {
            call.awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw UnreachableException(e)
        }

        response.use { res ->
            if (!res.isSuccessful) {
                val text = runCatching { res.body.string() }.getOrDefault("")
                val error = runCatching { ZkJson.decodeFromString(ErrorBody.serializer(), text).error }.getOrNull()
                if (res.code == 401) onUnauthorized(credentials)
                if (isGatewayAnswer(res.code, error)) throw UnreachableException(SERVER_UNREACHABLE, cause = null)
                throw ApiException(
                    res.code,
                    error?.code.orEmpty(),
                    error?.message?.ifBlank { null } ?: "The server answered ${res.code}.",
                )
            }

            send(StreamItem.Opened)

            val parsed = Channel<ParsedItem>(capacity = CHANNEL_CAPACITY)
            val readerError = Channel<Throwable>(capacity = 1)
            val reader = launch(io) {
                try {
                    readSse(res.body.source()) { event, data -> parsed(event, data)?.let { parsed.send(it) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    // Closing the call on cancellation aborts the blocking read: do not treat as unreachable.
                    if (!call.isCanceled()) readerError.trySend(UnreachableException(e))
                } catch (e: Throwable) {
                    readerError.trySend(e)
                } finally {
                    parsed.close()
                }
            }

            try {
                while (true) {
                    var next: ParsedItem? = parsed.receiveCatching().getOrNull() ?: break
                    val batch = ArrayList<LogEvent>()
                    while (next is ParsedItem.Event) {
                        batch.add(next.event)
                        next = if (batch.size < MAX_BATCH_SIZE) parsed.tryReceive().getOrNull() else null
                    }
                    if (batch.isNotEmpty()) send(StreamItem.Events(batch))
                    if (next is ParsedItem.Other) send(next.item)
                }
            } finally {
                call.cancel()
                reader.cancel()
            }

            readerError.tryReceive().getOrNull()?.let { throw it }
        }
    }

    private companion object {
        const val CHANNEL_CAPACITY = 512
        const val MAX_BATCH_SIZE = 500
    }
}

/** Parses SSE frames from [source] and invokes [onMessage] with the event type and the `data` of each that has data. */
internal suspend fun readSse(source: BufferedSource, onMessage: suspend (event: String, data: String) -> Unit) {
    val data = ArrayList<String>()
    var event = LOG_EVENT
    while (true) {
        val line = source.readUtf8Line()
        if (line.isNullOrEmpty()) {
            if (data.isNotEmpty()) onMessage(event, data.joinToString("\n"))
            if (line == null) return
            data.clear()
            event = LOG_EVENT
            continue
        }
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) { // empty for a comment
            "event" -> event = value.ifEmpty { LOG_EVENT }
            "data" -> data += value
        }
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                response.close()
                return
            }
            cont.resume(response)
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
}
