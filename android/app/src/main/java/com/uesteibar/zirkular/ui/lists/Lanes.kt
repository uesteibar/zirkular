package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Drop
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LanePatch
import com.uesteibar.zirkular.replica.Placement
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.everyEpic
import com.uesteibar.zirkular.replica.projectsPersonalFirst

/*
 * Board columns, lane grouping, and drop target neighbor planning,
 * matching `web/src/views/board/lanes.ts` and `web/src/views/board/dropTarget.ts`.
 */

/** Columns of the board in web order (`Done` starts collapsed; `Canceled` is appended when shown). */
val BOARD_COLUMNS: List<String> = listOf(
    IssueStatus.Backlog.wire,
    IssueStatus.Todo.wire,
    IssueStatus.InProgress.wire,
    IssueStatus.Waiting.wire,
    IssueStatus.InReview.wire,
    IssueStatus.Done.wire,
)

/**
 * The column a board opens on: the [remembered] one if it is on the board, else the first with a status
 * among [shown] (those of the issues shown), else the first.
 */
fun openingColumn(columns: List<String>, shown: List<String>, remembered: String?): Int =
    columns.indexOf(remembered).takeIf { it >= 0 } ?: columns.indexOfFirst { it in shown }.coerceAtLeast(0)

enum class Grouping(val wire: String, val label: String) {
    None("none", "None"),
    Epic("epic", "Epic"),
    Assignee("assignee", "Assignee"),
    Project("project", "Project"),
}

/** Groupings offered on a single project page (matching `web/src/views/board/lanes.ts`). */
val PROJECT_GROUPINGS: List<Grouping> = listOf(Grouping.None, Grouping.Epic, Grouping.Assignee)

/** Groupings offered on the all-projects page. */
val ALL_PROJECT_GROUPINGS: List<Grouping> = listOf(Grouping.Project, Grouping.None, Grouping.Assignee)

/** Scope key for the all-projects view (`project/all`). */
const val ALL_SCOPE = "all"

/** Scope key for My issues (`my`). */
const val MY_SCOPE = "my"

/** Lane id when ungrouped. */
const val ALL_LANE = "_all"

/** Lane id for issues without an epic or assignee. */
const val NO_LANE = "_none"

data class Lane(
    val id: String,
    val label: String,
    /** Member id for assignee lanes, null for "No assignee", absent for non-assignee lanes. */
    val assigneeId: String? = null,
    val isAssigneeLane: Boolean = false,
    /** Project id for project lanes: a drop stays in this project. */
    val projectId: String? = null,
    /** What dropping a card into this lane patches (null if unchanged or archived epic). */
    val set: LanePatch? = null,
    val match: (Issue) -> Boolean,
)

/** On an epic page every issue shares that epic, so grouping by epic collapses to None. */
fun effectiveGrouping(grouping: Grouping, onEpic: Boolean): Grouping =
    if (grouping == Grouping.Epic && onEpic) Grouping.None else grouping

/** Available groupings for a project or all-projects scope. */
fun availableGroupings(onAll: Boolean, onEpic: Boolean): List<Grouping> =
    if (onAll) ALL_PROJECT_GROUPINGS else PROJECT_GROUPINGS.filterNot { it == Grouping.Epic && onEpic }

/**
 * Computes non-empty lanes for a project (or all projects when [projectId] is null),
 * matching `web/src/views/board/lanes.ts` `laneDefs`.
 */
fun laneDefs(
    r: Replica,
    projectId: String?,
    issues: List<Issue>,
    by: Grouping,
    me: String = "",
    includeCanceled: Boolean = false,
): List<Lane> {
    if (by == Grouping.None) {
        return listOf(Lane(id = ALL_LANE, label = "", match = { true }))
    }
    val raw: List<Lane> = when (by) {
        Grouping.Project -> {
            val projects = if (projectId != null) {
                listOfNotNull(r.projects[projectId])
            } else {
                projectsPersonalFirst(r, me)
            }
            projects.map { p ->
                Lane(
                    id = p.id,
                    label = p.name,
                    projectId = p.id,
                    set = null,
                    match = { it.projectId == p.id },
                )
            }
        }
        Grouping.Epic -> {
            val epics = if (projectId != null) everyEpic(r, projectId) else emptyList()
            epics.map { e ->
                Lane(
                    id = e.id,
                    label = if (e.archived) "${e.name} (archived)" else e.name,
                    // An archived epic still shows its issues, but nothing can be dropped into it.
                    set = if (e.archived) null else LanePatch(epicId = SetTo(e.id)),
                    match = { it.epicId == e.id },
                )
            } + Lane(
                id = NO_LANE,
                label = "No epic",
                set = LanePatch(epicId = SetTo(null)),
                match = { it.epicId.isNullOrEmpty() },
            )
        }
        Grouping.Assignee -> {
            fun members(kind: String) =
                r.members.values.filter { it.kind == kind }.sortedBy { it.createdAt }
            val ordered = members("human") + members("agent")
            ordered.map { m ->
                Lane(
                    id = m.id,
                    label = m.name,
                    assigneeId = m.id,
                    isAssigneeLane = true,
                    set = LanePatch(assigneeId = SetTo(m.id)),
                    match = { it.assigneeId == m.id },
                )
            } + Lane(
                id = NO_LANE,
                label = "No assignee",
                assigneeId = null,
                isAssigneeLane = true,
                set = LanePatch(assigneeId = SetTo(null)),
                match = { it.assigneeId.isNullOrEmpty() },
            )
        }
        Grouping.None -> emptyList()
    }
    return raw.filter { lane ->
        issues.any { (includeCanceled || it.status != IssueStatus.Canceled.wire) && lane.match(it) }
    }
}

fun laneKey(scope: String, by: Grouping, laneId: String): String = "$scope:${by.wire}:$laneId"
fun doneKey(scope: String): String = "$scope:done"
fun canceledKey(scope: String): String = "$scope:canceled"

/**
 * Computes `before` and `after` neighbors for a drop at [index] among [keys] (cards staying in
 * the cell, top to bottom, excluding the dragged card), matching `web/src/views/board/dropTarget.ts`.
 */
fun neighborsAt(
    keys: List<String>,
    index: Int,
    eligible: (String) -> Boolean = { true },
): Placement {
    val clamped = index.coerceIn(0, keys.size)
    val below = keys.drop(clamped).firstOrNull(eligible)
    val above = keys.take(clamped).asReversed().firstOrNull(eligible)
    return Placement(before = below, after = above)
}

/** Builds a [Drop] for landing on [lane] + [status] at [placement]. */
fun dropOnto(lane: Lane, status: String, placement: Placement): Drop = Drop(
    status = status,
    before = placement.before,
    after = placement.after,
    lane = lane.set,
    project = lane.projectId,
)
