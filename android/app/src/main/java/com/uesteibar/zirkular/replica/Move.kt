package com.uesteibar.zirkular.replica

import kotlinx.serialization.Serializable

/* What a drop on a board or a list asks of the server, as the web plans it (web/src/replica/move.ts). */

/** The body of `POST /api/issues/{key}/move`: a field left out is null. */
@Serializable
data class MoveBody(val status: String? = null, val before: String? = null, val after: String? = null, val note: String? = null)

/** A value a PATCH writes: `null` clears the field. A field the PATCH leaves alone has no [SetTo] at all. */
data class SetTo(val value: String?)

/** The fields a lane sets, and the PATCH that writes them: an epic or an assignee. */
data class LanePatch(val epicId: SetTo? = null, val assigneeId: SetTo? = null)

/** Where a card or row was dropped: its status, the lane's own fields, and the neighbors. */
data class Drop(
    val status: String,
    /** The neighbor the drop lands directly above. */
    val before: String? = null,
    /** The neighbor the drop lands directly below. */
    val after: String? = null,
    /** What the lane the drop landed in sets: an epic or an assignee. */
    val lane: LanePatch? = null,
    /** The project of the lane the drop landed in, when the lane stands for one. */
    val project: String? = null,
)

/** Moving an issue between projects does not exist: a project lane takes only its own issues. */
fun staysInProject(issue: Issue, project: String?): Boolean = project.isNullOrEmpty() || issue.projectId == project

data class MovePlan(
    /** The one `move` call, if the issue changes status or place. */
    val move: MoveBody?,
    /** The PATCH for what the lane changes, if anything. */
    val patch: LanePatch?,
    /** The rank to show until the log delivers the real one. */
    val rank: String?,
)

/**
 * What a drop asks of the server: one `move` for status and place, plus a PATCH
 * when the lane changes the epic or the assignee. `null` when nothing changes.
 */
fun planMove(r: Replica, key: String, drop: Drop): MovePlan? {
    val issue = r.issues[key] ?: return null
    if (!staysInProject(issue, drop.project)) return null
    val statusChanged = drop.status != issue.status
    val column = r.issues.values
        .filter { it.projectId == issue.projectId && it.status == drop.status && it.key != key }
        .sortedWith(byRank)
    val placement = Placement(before = drop.before, after = drop.after)
    // A neighbor the server would refuse is no neighbor: the issue goes first.
    val usable = if (slotRange(column, placement) != null) placement else Placement()
    val rank = rankFor(column, usable, if (statusChanged) null else issue.rank)

    val patch = LanePatch(
        epicId = drop.lane?.epicId?.takeIf { it.value != issue.epicId },
        assigneeId = drop.lane?.assigneeId?.takeIf { it.value != issue.assigneeId },
    )

    val hasNeighbor = usable.before != null || usable.after != null
    // Without a neighbor in the same status there is nothing to order against.
    val moves = statusChanged || (hasNeighbor && rank != null)
    val move = if (moves) MoveBody(status = drop.status.takeIf { statusChanged }, before = usable.before, after = usable.after) else null
    val hasPatch = patch.epicId != null || patch.assigneeId != null
    if (move == null && !hasPatch) return null
    return MovePlan(move = move, patch = patch.takeIf { hasPatch }, rank = if (moves) rank ?: issue.rank else null)
}
