package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.LinkArg
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.CardPlace
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.dueRestore
import com.uesteibar.zirkular.replica.dueWrite
import com.uesteibar.zirkular.replica.duplicateCancels
import com.uesteibar.zirkular.replica.duplicateLine
import com.uesteibar.zirkular.replica.linkProblem
import com.uesteibar.zirkular.replica.lockOwner
import com.uesteibar.zirkular.replica.unlinkedLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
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

    /** Undo of a status change: each issue goes back to its own place, in the order given. */
    private fun backTo(places: List<Pair<String, CardPlace>>): () -> Unit = {
        places.forEach { (key, place) -> send({ writes.undoStatus(key, place) }) }
    }

    fun setStatus(
        key: String,
        to: String,
        note: String? = null,
        closeSubIssues: Boolean = false,
        stayNote: String? = null,
        toast: String? = null,
    ) {
        if (issue(key) == null) return
        val back = backTo(writes.standing(key, closeSubIssues))
        send({ writes.updateIssue(key, IssuePatch(status = to, note = note, closeSubIssues = if (closeSubIssues) true else null)) }) {
            when {
                closeSubIssues -> toasts.show(
                    listOfNotNull("$key ${if (to == CANCELED) "canceled" else "marked Done"}", stayNote).joinToString(". ") + ".",
                    back,
                )
                note != null -> toasts.show("$key moved to ${STATUS_LABEL[to]}", back)
                toast != null -> toasts.show(toast, back)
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

    /** Adds the relation [kind] between [key], the issue on screen, and [other]. */
    fun addRelation(key: String, kind: RelationKind, other: String) {
        if (kind == RelationKind.Duplicate) return markDuplicate(key, other)
        val link = kind.link(key, other)
        linkProblem(writes.view(), link.kind, link.from, link.to)?.let { return toasts.show(it.line) }
        send({ writes.addLink(link.from, link.kind, link.to) })
    }

    /** Takes the link away at once; Undo puts it back. */
    fun unlink(link: IssueLink) {
        send({ writes.removeLink(link.from, link.kind, link.to) }) {
            toasts.show(unlinkedLine(link)) { send({ writes.addLink(link.from, link.kind, link.to) }) }
        }
    }

    /**
     * "Duplicate of": the link, and the duplicate goes to Canceled when it may. Undo puts it back where it stood,
     * then takes the link away; a refused move keeps the link.
     */
    private fun markDuplicate(dup: String, canonical: String) {
        val r = writes.view()
        linkProblem(r, LinkKind.DUPLICATE_OF, dup, canonical)?.let { return toasts.show(it.line) }
        val issue = r.issues[dup] ?: return
        val me = writes.actorId()
        val cancels = duplicateCancels(r, issue, me)
        val owner = lockOwner(r, issue, me)?.short
        val (_, place) = writes.standing(dup).single()
        send({ writes.addLink(dup, LinkKind.DUPLICATE_OF, canonical) }) {
            toasts.show(duplicateLine(dup, canonical, cancels, owner)) {
                val unlink = IssuePatch(removeLinks = listOf(LinkArg(LinkKind.DUPLICATE_OF, canonical)))
                if (cancels) {
                    val back = scope.async { writes.undoStatus(dup, place) }
                    send({ writes.updateIssue(dup, unlink, after = { back.await() }) })
                } else {
                    send({ writes.updateIssue(dup, unlink) })
                }
            }
        }
    }

    private companion object {
        const val CANCELED = "canceled"
        const val LABEL_EXISTS = "conflict"
    }
}
