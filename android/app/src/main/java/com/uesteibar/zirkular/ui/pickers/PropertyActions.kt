package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.dueRestore
import com.uesteibar.zirkular.replica.dueWrite
import com.uesteibar.zirkular.replica.linkProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/** What a pick sends. The write is optimistic and reaches the server at once; a refusal comes back as a toast. */
class PropertyActions(
    private val writes: ReplicaWrites,
    private val toasts: Toaster,
    private val scope: CoroutineScope,
) {
    private fun issue(key: String): Issue? = writes.view().issues[key]

    /** Runs a write; the server's words (or the offline reason) go to a toast when it is refused. */
    private fun send(block: suspend () -> WriteResult<*>, onOk: () -> Unit = {}) {
        scope.launch {
            when (val r = block()) {
                is WriteResult.Ok -> onOk()
                is WriteResult.Refused -> toasts.show(r.message)
            }
        }
    }

    /** Undo sends the real inverse write, now. */
    private fun inverse(key: String, patch: IssuePatch): () -> Unit = { send({ writes.updateIssue(key, patch) }) }

    fun setStatus(
        key: String,
        to: String,
        note: String? = null,
        closeSubIssues: Boolean = false,
        stayNote: String? = null,
        toast: String? = null,
    ) {
        val before = issue(key)?.status ?: return
        val subs = if (closeSubIssues) writes.view().let { r -> com.uesteibar.zirkular.replica.subIssues(r, key).mapNotNull { r.issues[it] } } else emptyList()
        val subsBefore = subs.filter { !com.uesteibar.zirkular.replica.isFinished(it.status) }.associate { it.key to it.status }
        send({ writes.updateIssue(key, IssuePatch(status = to, note = note, closeSubIssues = if (closeSubIssues) true else null)) }) {
            when {
                closeSubIssues -> toasts.show(
                    listOfNotNull("$key ${if (to == CANCELED) "canceled" else "marked Done"}", stayNote).joinToString(". ") + ".",
                ) {
                    send({ writes.updateIssue(key, IssuePatch(status = before)) })
                    subsBefore.forEach { (k, s) -> send({ writes.updateIssue(k, IssuePatch(status = s)) }) }
                }
                note != null -> toasts.show("$key moved to ${STATUS_LABEL[to]}", inverse(key, IssuePatch(status = before)))
                toast != null -> toasts.show(toast, inverse(key, IssuePatch(status = before)))
            }
        }
    }

    fun setAssignee(key: String, memberId: String?) {
        val before = issue(key)?.assigneeId
        if (before == memberId) return
        val member = memberId?.let { writes.view().members[it] }
        send({ writes.updateIssue(key, IssuePatch(assigneeId = SetTo(memberId))) }) {
            val back = inverse(key, IssuePatch(assigneeId = SetTo(before)))
            if (member?.isAgent == true) toasts.show("Assigned to ${member.short}. It sees it in its next feed read.", back)
        }
    }

    fun setEpic(key: String, epicId: String?) {
        if (issue(key)?.epicId == epicId) return
        send({ writes.updateIssue(key, IssuePatch(epicId = SetTo(epicId))) })
    }

    fun createEpicAndSet(key: String, projectId: String, name: String) {
        scope.launch {
            when (val made = writes.createEpic(projectId, name)) {
                is WriteResult.Ok -> setEpic(key, made.value.id)
                is WriteResult.Refused -> toasts.show(made.message)
            }
        }
    }

    fun toggleLabel(key: String, label: String) {
        val labels = issue(key)?.labels ?: return
        if (label !in labels) return addLabel(key, label)
        send({ writes.updateIssue(key, IssuePatch(removeLabels = listOf(label))) })
    }

    private fun addLabel(key: String, label: String) {
        send({ writes.updateIssue(key, IssuePatch(addLabels = listOf(label))) })
    }

    /** A label that does not exist yet is created first; one that already does (a 409) is as good as made. */
    fun createLabelAndAdd(key: String, name: String) {
        scope.launch {
            when (val made = writes.createLabel(name)) {
                is WriteResult.Ok -> addLabel(key, name)
                is WriteResult.Refused -> if (made.code == LABEL_EXISTS) addLabel(key, name) else toasts.show(made.message)
            }
        }
    }

    /** [to] is the day and time on this phone's clock. Undo puts back the zone the time was set in too. */
    fun setDue(key: String, to: Due?) {
        val before = issue(key) ?: return
        val now = ZonedDateTime.now()
        if (dueOf(before, now.zone) == to) return
        send({ writes.updateIssue(key, dueWrite(to, before.dueTime != null, now.zone)) }) {
            toasts.show(if (to == null) "Due date removed" else "Due ${dueLabel(to, now.toLocalDate())}") {
                // Off screen (another workspace is open) the issue can't be read: it has the time this pick gave it.
                val hasTime = issue(key)?.let { it.dueTime != null } ?: (to?.time != null)
                send({ writes.updateIssue(key, dueRestore(before, hasTime)) })
            }
        }
    }

    fun setComplexity(key: String, value: String?) {
        val before = issue(key)?.complexity
        if (before == value) return
        send({ writes.updateIssue(key, IssuePatch(complexity = SetTo(value))) }) {
            toasts.show(if (value == null) "Complexity removed" else "Complexity set to ${COMPLEXITY_LABEL[value]}", inverse(key, IssuePatch(complexity = SetTo(before))))
        }
    }

    /** Makes [key] a sub-issue of [parent], or takes it out of its [current] parent when [parent] is null. */
    fun setParent(key: String, parent: String?, current: String?) {
        if (parent == current) return
        val r = writes.view()
        if (parent != null) {
            val problem = linkProblem(r, LinkKind.PARENT, key, parent)
            if (problem != null) return toasts.show(problem.line)
            send({ writes.addLink(key, LinkKind.PARENT, parent) }) {
                toasts.show("$key is now a sub-issue of $parent") { send({ writes.removeLink(key, LinkKind.PARENT, parent) }) }
            }
        } else if (current != null) {
            send({ writes.removeLink(key, LinkKind.PARENT, current) }) {
                toasts.show("$key removed from $current") { send({ writes.addLink(key, LinkKind.PARENT, current) }) }
            }
        }
    }

    private companion object {
        const val CANCELED = "canceled"
        const val LABEL_EXISTS = "conflict"
    }
}
