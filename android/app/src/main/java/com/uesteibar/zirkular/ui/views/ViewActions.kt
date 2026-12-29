package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.api.ViewPatch
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.icons.ZkIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What people do to views, with the words that go with it. [scope] outlives the page, so that a write on its way
 * and the Undo of a delete do not end with it.
 */
class ViewActions(
    private val replica: ReplicaStore,
    private val writes: ReplicaWrites,
    private val toasts: ZkToastState,
    private val scope: CoroutineScope,
    private val changes: ViewChanges,
) {
    /** Saves what you changed in [view], for everyone. */
    fun save(view: SavedView) {
        scope.launch {
            val change = changes.take(view)
            when (val answer = writes.updateView(view.id, change.toPatch())) {
                is WriteResult.Ok -> saidSaved(view.projectId)
                is WriteResult.Refused -> {
                    putBack(view.id, change)
                    refused(answer)
                }
            }
        }
    }

    /**
     * Saves the [form] open on [view]. It has what was changed before it opened, so that goes with it. The form stays up
     * until the server answers: a refusal is said in it, and what was changed is there again when it is canceled.
     */
    fun saveForm(view: SavedView, form: ViewForm, onSaved: () -> Unit, onRefused: (String) -> Unit) {
        val patch = form.patch(view)
        if (patch == ViewPatch()) return onSaved()
        val held = changes.of(view)
        scope.launch {
            when (val answer = writes.updateView(view.id, patch)) {
                is WriteResult.Ok -> {
                    onSaved()
                    saidSaved(view.projectId)
                }
                is WriteResult.Refused -> {
                    putBack(view.id, held)
                    onRefused(answer.message)
                }
            }
        }
    }

    private fun putBack(id: String, change: ViewChange) {
        replica.state.value.view.views[id]?.let { changes.putBack(it, change) }
    }

    /** Makes the view of a new [form]. The form stays up until the server answers: a refusal is said in it. */
    fun create(projectId: String, form: ViewForm, onCreated: (SavedView) -> Unit, onRefused: (String) -> Unit) {
        val made = form.over(ViewForm.blank(projectId))
        scope.launch {
            when (val answer = writes.createView(projectId, form.name, made.filters, made.display, form.sent?.key)) {
                is WriteResult.Ok -> {
                    onCreated(answer.value)
                    saidSaved(projectId)
                }
                is WriteResult.Refused -> onRefused(answer.message)
            }
        }
    }

    fun duplicate(view: SavedView, onCreated: (SavedView) -> Unit) {
        scope.launch {
            when (val answer = writes.duplicateView(view.id)) {
                is WriteResult.Ok -> onCreated(answer.value)
                is WriteResult.Refused -> refused(answer)
            }
        }
    }

    /** [by] is -1 for one place to the left. */
    fun move(view: SavedView, by: Int) {
        scope.launch { (writes.moveView(view.id, by) as? WriteResult.Refused)?.let(::refused) }
    }

    /** Deletes at once and offers a real restore. [onLeave] runs before the view goes, [onBack] as soon as Undo brings it back. */
    fun delete(view: SavedView, onLeave: () -> Unit, onBack: (SavedView) -> Unit) {
        onLeave()
        val deleting = scope.async {
            val answer = writes.deleteView(view.id)
            if (answer is WriteResult.Refused) refused(answer)
            answer !is WriteResult.Refused
        }
        val withdraw = toasts.show(
            message = VIEW_DELETED,
            actionLabel = "Undo",
            icon = ZkIcons.Trash2,
            onAction = { scope.launch { restore(view, onBack) } },
        )
        scope.launch { if (!deleting.await()) withdraw() }
    }

    /** The view shows again before the server answers, and [onBack] does not wait for more. */
    private suspend fun restore(view: SavedView, onBack: (SavedView) -> Unit) = coroutineScope {
        val back = launch {
            replica.state.first { view.id in it.view.views }
            onBack(view)
        }
        val answer = writes.restoreView(view.id)
        if (answer is WriteResult.Refused) {
            back.cancel()
            refused(answer)
        }
    }

    private fun saidSaved(projectId: String) {
        val project = replica.state.value.view.projects[projectId]?.name ?: "the project"
        toasts.show("View saved for everyone in $project", icon = ZkIcons.Check)
    }

    private fun refused(answer: WriteResult.Refused) {
        toasts.show(answer.message, icon = ZkIcons.X)
    }

    private companion object {
        const val VIEW_DELETED = "View deleted. Its issues stay"
    }
}
