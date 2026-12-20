package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.PullRequestsPatch
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkToasts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What the issue page writes besides the property pickers. Every write is optimistic and goes out at
 * once; a refusal comes back as a toast in the server's words, and an Undo sends the real inverse write.
 */
class IssueActions(
    private val writes: ReplicaWrites,
    private val toasts: ZkToasts,
    private val scope: CoroutineScope,
) {
    private fun <T> send(block: suspend () -> WriteResult<T>, onOk: (T) -> Unit = {}): Job = scope.launch {
        when (val r = block()) {
            is WriteResult.Ok -> onOk(r.value)
            is WriteResult.Refused -> toasts.show(r.message)
        }
    }

    /** Sends a comment; [onSent] runs once it is in, so the bar can clear. */
    fun comment(key: String, body: String, replyTo: String?, replyToAuthor: String?, onResult: (Boolean) -> Unit) {
        scope.launch {
            when (val r = writes.addComment(key, body, replyTo = replyTo, replyToAuthor = replyToAuthor)) {
                is WriteResult.Ok -> onResult(true)
                is WriteResult.Refused -> {
                    toasts.show(r.message)
                    onResult(false)
                }
            }
        }
    }

    fun saveDescription(key: String, text: String) {
        send({ writes.updateIssue(key, IssuePatch(description = text)) })
    }

    fun release(key: String) {
        send({ writes.releaseClaim(key) }) { toasts.show("$key released") }
    }

    fun pause(key: String) {
        send({ writes.pauseIssue(key) }) { toasts.show("$key paused") { send({ writes.resumeIssue(key) }) } }
    }

    fun resume(key: String) {
        send({ writes.resumeIssue(key) }) { toasts.show("$key resumed") { send({ writes.pauseIssue(key) }) } }
    }

    /** Deletes now. The Undo waits only for the delete to land, then restores. */
    fun delete(key: String) {
        val deleting = send({ writes.deleteIssue(key) })
        toasts.show("$key deleted") {
            scope.launch {
                deleting.join()
                send({ writes.restoreIssue(key) })
            }
        }
    }

    fun unlinkPullRequest(key: String, url: String) {
        send({ writes.updateIssue(key, IssuePatch(pullRequests = PullRequestsPatch(remove = listOf(url)))) }) {
            toasts.show("Unlinked ${describePullRequest(url).label} from $key") {
                send({ writes.updateIssue(key, IssuePatch(pullRequests = PullRequestsPatch(add = listOf(url)))) })
            }
        }
    }

    fun attach(key: String, name: String, type: String, bytes: ByteArray) {
        send({ writes.uploadFile(key, name, type, bytes) }) { toasts.show("Attached $name") }
    }

    fun removeFile(id: String, name: String) {
        send({ writes.removeFile(id) }) { toasts.show("Removed $name") { send({ writes.restoreFile(id) }) } }
    }
}
