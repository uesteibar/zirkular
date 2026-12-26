package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkToastState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch

/** As long as the web's (`TOAST_SUMMARY_MAX`). */
private const val SUMMARY_MAX = 48

/** The web's words for an answer that went out (`views/decision/send.ts`). */
fun sentMessage(agents: String, summary: String): String {
    val clipped = if (summary.length > SUMMARY_MAX) summary.take(SUMMARY_MAX - 1) + "…" else summary
    return "Sent to $agents: $clipped"
}

/**
 * Says that the answers [sent] went out, with Undo until [until] (wall clock), and without one when that is past.
 * An answer the server refuses takes the message away.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun ZkToastState.showSent(
    message: String,
    until: Long,
    sent: Collection<Deferred<WriteResult<*>>>,
    scope: CoroutineScope,
    onUndo: () -> Unit,
) {
    // Refused already (offline): nothing went out.
    if (sent.any { it.isCompleted && it.getCompleted() is WriteResult.Refused }) return
    val away = if (now() < until) showUndo(message, until = until, onUndo = onUndo) else show(message)
    for (answer in sent) {
        scope.launch { if (answer.await() is WriteResult.Refused) away() }
    }
}

/** The Undo messages of one workspace's Mentions: they go when its shell goes. */
class MentionsToasts(private val toasts: ZkToastState) {
    private val shown = mutableListOf<() -> Unit>()
    private var closed = false

    /** Says nothing once closed: a mark can land after its workspace was left. */
    fun offer(message: String, undo: () -> Unit) {
        if (!closed) shown += toasts.showUndo(message, onUndo = undo)
    }

    fun close() {
        closed = true
        shown.forEach { it() }
        shown.clear()
    }
}
