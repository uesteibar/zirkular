package com.uesteibar.zirkular.session

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.replica.WriteResult
import kotlinx.coroutines.CancellationException

/**
 * What an owner does to a workspace, and what moves the member between them. The phone is where the
 * change leaves it once a call returns: in the new workspace, or out of the one that is gone. Refusals
 * carry the server's own words.
 */
class WorkspaceWrites(private val sessions: SessionRepository, private val now: () -> Long = System::currentTimeMillis) {
    /** Creates a workspace of the member's own, and opens it. */
    suspend fun create(name: String, slug: String): WriteResult<Workspace> =
        write { createWorkspace(it, name, slug) }.then { sessions.openWorkspace(slug) }

    suspend fun update(workspace: String, name: String, slug: String): WriteResult<Workspace> =
        write { updateWorkspace(it, workspace, name, slug) }.then { sessions.refresh() }

    /**
     * Sets or, with null, removes the picture. The address is looked up by id, so that an Undo
     * still reaches a workspace renamed since.
     */
    suspend fun setPicture(workspace: Workspace, picture: String?): WriteResult<Workspace> {
        val slug = sessions.session()?.workspaces?.find { it.id == workspace.id }?.slug ?: workspace.slug
        return write { setWorkspacePicture(it, slug, picture) }.then { sessions.refresh() }
    }

    /** The server can still [restore] it for a while: see [StoredSession.restorable]. */
    suspend fun delete(workspace: Workspace): WriteResult<Unit> =
        write { deleteWorkspace(it, workspace.slug) }.then {
            sessions.keepDeleted(DeletedWorkspace(workspace.slug, workspace.name, now()))
            sessions.refresh()
        }

    /** Undoes a [delete], and opens the workspace again. */
    suspend fun restore(workspace: String): WriteResult<Workspace> =
        write { restoreWorkspace(it, workspace) }.then {
            sessions.keepDeleted(null)
            sessions.openWorkspace(workspace)
        }

    suspend fun setRole(workspace: String, memberId: String, role: String): WriteResult<Workspace> =
        write { setWorkspaceRole(it, workspace, memberId, role) }.then { sessions.refresh() }

    /** Takes a member out of a workspace; the reader's own id leaves it. */
    suspend fun remove(workspace: String, memberId: String): WriteResult<Unit> =
        write { removeFromWorkspace(it, workspace, memberId); Unit }.then { sessions.refresh() }

    /** Takes a project of the open workspace to the one at [to]. */
    suspend fun transfer(projectId: String, to: String): WriteResult<Unit> =
        write { transferProject(it, projectId, to); Unit }

    /** Who is in a workspace, open or not. */
    suspend fun membersOf(workspace: String): WriteResult<List<Member>> = write { membersOf(it, workspace) }

    private suspend fun <T> write(call: suspend ZirkularApi.(Credentials) -> T): WriteResult<T> {
        val credentials = sessions.credentials() ?: return WriteResult.Refused("Not signed in")
        return try {
            WriteResult.Ok(sessions.api.call(credentials), emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            WriteResult.Refused(e.message.orEmpty(), code = e.code)
        } catch (e: UnreachableException) {
            WriteResult.Refused(e.message.orEmpty(), offline = true)
        }
    }

    private suspend fun <T> WriteResult<T>.then(move: suspend () -> Unit): WriteResult<T> {
        if (this is WriteResult.Ok) move()
        return this
    }
}
