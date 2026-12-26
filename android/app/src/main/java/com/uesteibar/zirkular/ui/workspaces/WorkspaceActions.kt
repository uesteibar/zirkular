package com.uesteibar.zirkular.ui.workspaces

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.session.DeletedWorkspace
import com.uesteibar.zirkular.session.WorkspaceWrites
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget
import com.uesteibar.zirkular.ui.shell.Place
import com.uesteibar.zirkular.ui.shell.ShellCarry
import kotlinx.coroutines.launch

/**
 * What the workspace sheets do. Each call answers null once it is done, with the phone maybe in another
 * workspace by then, or the server's refusal, which the sheet that asked shows.
 */
class WorkspaceActions(
    private val writes: WorkspaceWrites,
    private val replicaWrites: ReplicaWrites,
    private val carry: ShellCarry,
    private val openLink: (AppLink) -> Unit,
) {
    fun open(link: AppLink) = openLink(link)

    suspend fun create(name: String, slug: String): String? {
        val left = carry.place
        carry.place = Place.Projects
        return arriving("$name created") { writes.create(name, slug) }.also { if (it != null) carry.place = left }
    }

    suspend fun save(workspace: Workspace, name: String, slug: String): String? =
        writes.update(workspace.slug, name, slug).refusal() ?: said("Workspace saved")

    /** Sets the picture, or removes it with null, and says so; a removal has an Undo. */
    suspend fun setPicture(workspace: Workspace, picture: String?) {
        val refusal = writes.setPicture(workspace, picture).refusal()
        val removed = workspace.avatarImage.takeIf { picture == null }
        when {
            refusal != null -> carry.toasts.show(refusal)
            picture != null -> carry.toasts.show("Picture updated")
            removed == null -> carry.toasts.show("Picture removed")
            else -> carry.toasts.showUndo("Picture removed") {
                carry.writeScope.launch { writes.setPicture(workspace, removed).refusal()?.let(carry.toasts::show) }
            }
        }
    }

    suspend fun setRole(workspace: Workspace, member: Member, role: String): String? =
        writes.setRole(workspace.slug, member.id, role).refusal()

    /** The workspace that opens next has the Undo: see [offerRestore]. */
    suspend fun delete(workspace: Workspace): String? = writes.delete(workspace).refusal()

    /** The Undo of a deleted workspace, in the one that opened next, and again after the app restarts. */
    fun offerRestore(deleted: DeletedWorkspace) {
        if (carry.offered == deleted) return
        carry.offered = deleted
        carry.toasts.showUndo("${deleted.name} deleted", key = deletedToast(deleted.slug)) { restore(deleted) }
    }

    /** Opens it again, or says why the server does not bring it back. */
    fun restore(deleted: DeletedWorkspace) {
        carry.writeScope.launch {
            val refusal = arriving("${deleted.name} restored") { writes.restore(deleted.slug) }
            // Restored by another button, its Undo has nothing left to do.
            if (refusal != null) carry.toasts.show(refusal) else carry.toasts.dismissKey(deletedToast(deleted.slug))
        }
    }

    suspend fun remove(workspace: Workspace, member: Member): String? =
        replicaWrites.removeMember(workspace.slug, member.id).refusal() ?: said("${member.short} removed")

    suspend fun leave(workspace: Workspace, me: Member): String? =
        arriving("You left ${workspace.name}") { writes.remove(workspace.slug, me.id) }

    /** Takes the project to [to], and the reader after it. */
    suspend fun transfer(project: Project, to: Workspace): String? {
        writes.transfer(project.id, to.slug).refusal()?.let { return it }
        carry.arrival = "${project.key} is in ${to.name} now"
        openLink(AppLink(to.slug, LinkTarget.Project(project.id)))
        return null
    }

    suspend fun membersOf(workspace: Workspace): WriteResult<List<Member>> = writes.membersOf(workspace.slug)

    /** Runs a write that ends in another workspace, which says [words] when it opens. */
    private suspend fun arriving(words: String, write: suspend () -> WriteResult<*>): String? {
        carry.arrival = words
        return write().refusal().also { if (it != null) carry.arrival = null }
    }

    private fun said(words: String): String? {
        carry.toasts.show(words)
        return null
    }

    private fun deletedToast(slug: String) = "deleted:$slug"

    private fun WriteResult<*>.refusal(): String? = (this as? WriteResult.Refused)?.message
}
