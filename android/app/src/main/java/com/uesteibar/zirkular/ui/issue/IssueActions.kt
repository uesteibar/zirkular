package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.PullRequestsPatch
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What the issue page writes besides the property pickers. Every write is optimistic and goes out at
 * once; a refusal comes back as a toast in the server's words, and an Undo sends the real inverse write.
 */
const val SAVE_FAILED = "Could not save. Your text is still here"
const val RETRY = "Retry"

class IssueActions(
    private val writes: ReplicaWrites,
    private val toasts: Toaster,
    private val scope: CoroutineScope,
) {
    private fun <T> send(block: suspend () -> WriteResult<T>, onOk: (T) -> Unit = {}): Job = scope.launch {
        when (val r = block()) {
            is WriteResult.Ok -> onOk(r.value)
            is WriteResult.Refused -> toasts.show(r.message)
        }
    }

    /** Sends a comment; [onResult] gets null once it is in, or what stopped it. */
    fun comment(
        key: String,
        body: String,
        replyTo: String?,
        replyToAuthor: String?,
        attachments: List<String> = emptyList(),
        sendKey: String? = null,
        onResult: (WriteResult.Refused?) -> Unit,
    ) {
        scope.launch {
            val r = writes.addComment(key, body, attachments, replyTo = replyTo, replyToAuthor = replyToAuthor, sendKey = sendKey)
            onResult(r as? WriteResult.Refused)
        }
    }

    /** The autosave could not write: the text stays in the editor, and Retry writes it again. */
    fun saveFailed(field: String, retry: () -> Unit) {
        toasts.showAction(SAVE_FAILED, RETRY, field, retry)
    }

    /** Files a comment did not keep: deleted without a word, as the web does. */
    fun discardFiles(ids: Collection<String>) {
        ids.forEach { id -> scope.launch { writes.removeFile(id) } }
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

    /** Deletes now. The Undo shows the issue at once, and goes out when the delete is in. */
    fun delete(key: String) {
        val deleting = scope.async {
            val r = writes.deleteIssue(key)
            if (r is WriteResult.Refused) toasts.show(r.message)
            r !is WriteResult.Refused
        }
        val withdraw = toasts.offer("$key deleted") { send({ writes.restoreIssue(key) }) }
        scope.launch { if (!deleting.await()) withdraw() }
    }

    fun unlinkPullRequest(key: String, url: String) {
        send({ writes.updateIssue(key, IssuePatch(pullRequests = PullRequestsPatch(remove = listOf(url)))) }) {
            toasts.show("Unlinked ${describePullRequest(url).label} from $key") {
                send({ writes.updateIssue(key, IssuePatch(pullRequests = PullRequestsPatch(add = listOf(url)))) })
            }
        }
    }

    /** Links [url], already in the canonical spelling; the page checks the paste before it gets here. */
    fun linkPullRequest(key: String, url: String) {
        send({ writes.updateIssue(key, IssuePatch(pullRequests = PullRequestsPatch(add = listOf(url)))) })
    }

    /** Creates a sub-issue in the parent's project and epic, then links it; [onDone] runs either way so its pending row goes. */
    fun addSubIssue(parent: Issue, title: String, onDone: () -> Unit) {
        scope.launch {
            val made = writes.createIssue(NewIssue(projectId = parent.projectId, title = title, epicId = parent.epicId, status = IssueStatus.Todo.wire))
            when (made) {
                is WriteResult.Refused -> toasts.show(made.message)
                is WriteResult.Ok -> when (val linked = writes.addLink(made.value.key, LinkKind.PARENT, parent.key)) {
                    is WriteResult.Refused -> toasts.show(linked.message)
                    is WriteResult.Ok -> Unit
                }
            }
            onDone()
        }
    }

    fun attach(key: String, name: String, type: String, bytes: ByteArray) {
        send({ writes.uploadFile(key, name, type, bytes) }) { toasts.show("Attached $name") }
    }

    fun removeFile(id: String, name: String) {
        send({ writes.removeFile(id) }) { toasts.show("Removed $name") { send({ writes.restoreFile(id) }) } }
    }
}
