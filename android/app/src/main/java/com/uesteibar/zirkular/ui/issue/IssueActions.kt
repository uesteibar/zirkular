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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What the issue page writes besides the property pickers. Every write is optimistic and goes out at
 * once; a refusal comes back as a toast in the server's words, and an Undo sends the real inverse write.
 */
private const val SAVE_FAILED = "Could not save. Your text is still here"
private const val RETRY = "Retry"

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

    /** Sends a comment; [onSent] runs once it is in, so the bar can clear. */
    fun comment(
        key: String,
        body: String,
        replyTo: String?,
        replyToAuthor: String?,
        attachments: List<String> = emptyList(),
        onResult: (Boolean) -> Unit,
    ) {
        scope.launch {
            when (val r = writes.addComment(key, body, attachments, replyTo = replyTo, replyToAuthor = replyToAuthor)) {
                is WriteResult.Ok -> onResult(true)
                is WriteResult.Refused -> {
                    toasts.show(r.message)
                    onResult(false)
                }
            }
        }
    }

    /** Writes the description as it is typed; the autosave decides what a refusal means, so there is no toast here. */
    suspend fun writeDescription(key: String, text: String): Boolean =
        writes.updateIssue(key, IssuePatch(description = text)) is WriteResult.Ok

    /** Writes the title as it is typed; the autosave decides what a refusal means, so there is no toast here. */
    suspend fun writeTitle(key: String, title: String): Boolean =
        writes.updateIssue(key, IssuePatch(title = title)) is WriteResult.Ok

    /** The autosave could not write: the text stays in the editor, and Retry writes it again. */
    fun saveFailed(retry: () -> Unit) {
        toasts.showAction(SAVE_FAILED, RETRY, retry)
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
