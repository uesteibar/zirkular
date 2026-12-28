package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.COMPLEXITIES
import com.uesteibar.zirkular.replica.DueWord
import com.uesteibar.zirkular.replica.FILTER_ME
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.assignablePeople
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.sameLabel
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import java.time.LocalDate

/* What a project page opens on, what its views' menu has, and what a new issue made there starts with. */

/** What a project's address shows. */
sealed interface PageOf {
    /** Not known yet, and the app has not caught up: it may still come. */
    data object Waiting : PageOf
    data object ProjectGone : PageOf
    data object ViewGone : PageOf

    /** [view] is null on All issues. */
    data class Shown(val view: SavedView?) : PageOf
}

fun pageOf(r: Replica, projectId: String, viewId: String?, caughtUp: Boolean): PageOf {
    val view = viewId?.let { r.views[it] }?.takeIf { it.projectId == projectId }
    return when {
        projectId !in r.projects -> if (caughtUp) PageOf.ProjectGone else PageOf.Waiting
        viewId == null || view != null -> PageOf.Shown(view)
        else -> if (caughtUp) PageOf.ViewGone else PageOf.Waiting
    }
}

/** Where the address of an epic, which has no page of its own, leads. */
enum class EpicAt { Waiting, NotFound, Found }

fun epicAt(r: Replica, projectId: String, epicId: String, caughtUp: Boolean): EpicAt = when {
    r.epics[epicId]?.projectId == projectId && projectId in r.projects -> EpicAt.Found
    caughtUp -> EpicAt.NotFound
    else -> EpicAt.Waiting
}

/** All issues of only this epic. */
fun onlyEpic(epicId: String): List<ViewFilter> = listOf(ViewFilter(FilterField.Epic.wire, ViewFilter.IS, listOf(epicId)))

enum class ViewMenuAction(val label: String) {
    Edit("Edit view"),
    Duplicate("Duplicate"),
    CopyLink("Copy link"),
    MoveLeft("Move left"),
    MoveRight("Move right"),
    Delete("Delete view"),
}

/** The menu of the view at [index] of [count]. */
fun viewMenu(index: Int, count: Int): List<ViewMenuAction> = ViewMenuAction.entries.filter {
    when (it) {
        ViewMenuAction.MoveLeft -> index > 0
        ViewMenuAction.MoveRight -> index < count - 1
        else -> true
    }
}

/** The view's address on the web. */
fun viewLink(server: String, workspaceSlug: String, view: SavedView): String =
    "${server.trimEnd('/')}/$workspaceSlug/project/${view.projectId}/view/${view.id}"

/** A layout this build does not know shows as a list. */
fun layoutOf(display: ViewDisplay): ProjectLayout =
    ProjectLayout.entries.firstOrNull { it.wire == display.layout } ?: ProjectLayout.List

/** What the filters of a page give an issue made there. */
data class FilledPicks(
    val status: String? = null,
    val assignee: String? = null,
    val epic: String? = null,
    val label: String? = null,
    val dueDate: String? = null,
    val complexity: String? = null,
)

/** Each filter with "is" and exactly one value gives it, if an issue made now can have it. */
fun filledBy(filters: List<ViewFilter>, r: Replica, projectId: String, me: String, today: LocalDate): FilledPicks {
    fun only(field: FilterField): String? = filters.of(field)?.takeIf { !it.isNot }?.values?.singleOrNull()
    return FilledPicks(
        status = only(FilterField.Status)?.takeIf { it in STARTING_STATUSES },
        assignee = only(FilterField.Assignee)?.let { if (it == FILTER_ME) me else it }?.takeIf { canHave(r, projectId, it) },
        epic = only(FilterField.Epic)?.takeIf { r.epics[it]?.run { this.projectId == projectId && !archived } == true },
        label = only(FilterField.Label)?.let { value -> r.labels.firstOrNull { sameLabel(it, value) } },
        dueDate = only(FilterField.Due)?.takeIf { it == DueWord.Today.wire }?.let { isoDay(today) },
        complexity = only(FilterField.Complexity)?.takeIf { it in COMPLEXITIES },
    )
}

private val STARTING_STATUSES =
    IssueStatus.entries.filter { it != IssueStatus.Done && it != IssueStatus.Canceled }.map { it.wire }

private fun canHave(r: Replica, projectId: String, memberId: String): Boolean {
    val member = r.members[memberId]?.takeIf { (it.revokedAt ?: 0L) == 0L } ?: return false
    return assignablePeople(r, projectId)?.any { it.id == member.id } ?: true
}
