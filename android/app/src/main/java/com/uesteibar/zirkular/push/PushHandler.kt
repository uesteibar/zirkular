package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Member
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** What a push does to the phone's notifications. */
interface PushNotifications {
    fun show(spec: NotificationSpec)
    fun clear(tag: String)
}

/**
 * A push body, from `data.p`, to a notification. Everything is on the phone: the keys are in the store, so
 * opening a push needs neither the server nor the tailnet. Anything it cannot open or does not understand is dropped.
 */
class PushHandler(
    private val store: PushStore,
    private val notifications: PushNotifications,
    /** The name of the workspace with that slug when it is not the open one. */
    private val otherWorkspace: suspend (slug: String?) -> String? = { null },
    /** The member who wrote, in the workspace with that slug. */
    private val author: suspend (slug: String?, actorId: String) -> Member? = { _, _ -> null },
    /** Outlives a push: a lookup that cannot be cancelled is left behind, not waited for. */
    private val lookups: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    suspend fun handle(body: String?) {
        if (body.isNullOrBlank()) return
        val keys = store.load()?.keys ?: return
        val plain = try {
            WebPushCrypto.decryptBase64Url(body, keys)
        } catch (e: PushDecryptException) {
            return
        }
        when (val message = PushPayload.parse(String(plain, Charsets.UTF_8))) {
            is PushMessage.Show -> notifications.show(
                NotificationRules.specFor(message, from = otherWorkspace(message.workspace), author = authorOf(message)),
            )
            is PushMessage.Clear -> notifications.clear(NotificationRules.tagFor(message))
            null -> Unit
        }
    }

    /** Null rather than late: a notification never waits long for its picture, or fails for it. A reminder has no author. */
    private suspend fun authorOf(message: PushMessage.Show): Member? {
        if (message.newest.kind == PushKind.Due) return null
        val id = message.newest.actorId ?: return null
        val found = lookups.async { runCatching { author(message.workspace, id) }.getOrNull() }
        return withTimeoutOrNull(AUTHOR_WAIT_MS) { found.await() }
    }

    companion object {
        const val AUTHOR_WAIT_MS = 1_000L
    }
}
