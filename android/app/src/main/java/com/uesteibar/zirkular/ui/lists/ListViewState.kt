package com.uesteibar.zirkular.ui.lists

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Layout of a project or all-projects page. */
enum class ProjectLayout(val label: String) {
    List("List"),
    Board("Board"),
}

/**
 * Shared UI state for lists and boards within a session (layout, grouping, done/canceled toggles,
 * collapsed lanes, and per-project filters). Matches `web/src/ui/state.ts` and `filters.ts`.
 */
@Stable
class ListsUiState(
    initialLayout: ProjectLayout = ProjectLayout.List,
) {
    var layout by mutableStateOf(initialLayout)
        private set

    var groupBy by mutableStateOf(Grouping.None)
        private set

    var groupByAll by mutableStateOf(Grouping.Project)
        private set

    var timelineNewestFirst by mutableStateOf(true)
        private set

    /** Project, epic and all-projects pages list sub-issues; one setting for every page, for this session. */
    var showSubIssues by mutableStateOf(true)
        private set

    private var doneOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var canceledOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var laneClosed by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var filtersByProject by mutableStateOf<Map<String, IssueFilters>>(emptyMap())
    private var boardColumnByScope by mutableStateOf<Map<String, String>>(emptyMap())

    fun selectLayout(next: ProjectLayout) {
        layout = next
    }

    fun toggleLayout() {
        layout = if (layout == ProjectLayout.List) ProjectLayout.Board else ProjectLayout.List
    }

    fun toggleSubIssues() {
        showSubIssues = !showSubIssues
    }

    fun toggleTimelineOrder() {
        timelineNewestFirst = !timelineNewestFirst
    }

    fun selectGrouping(onAll: Boolean, next: Grouping) {
        if (onAll) groupByAll = next else groupBy = next
    }

    fun groupingFor(onAll: Boolean, onEpic: Boolean): Grouping {
        val raw = if (onAll) groupByAll else groupBy
        val allowed = availableGroupings(onAll = onAll, onEpic = onEpic)
        val eff = effectiveGrouping(raw, onEpic)
        return if (eff in allowed) eff else allowed.first()
    }

    fun isDoneOpen(scope: String): Boolean = doneOpen[doneKey(scope)] == true

    fun toggleDone(scope: String) {
        val k = doneKey(scope)
        doneOpen = doneOpen + (k to !(doneOpen[k] == true))
    }

    fun isCanceledOpen(scope: String): Boolean = canceledOpen[canceledKey(scope)] == true

    fun toggleCanceled(scope: String) {
        val k = canceledKey(scope)
        canceledOpen = canceledOpen + (k to !(canceledOpen[k] == true))
    }

    fun isLaneClosed(scope: String, by: Grouping, laneId: String): Boolean =
        laneClosed[laneKey(scope, by, laneId)] == true

    fun toggleLane(scope: String, by: Grouping, laneId: String) {
        val k = laneKey(scope, by, laneId)
        laneClosed = laneClosed + (k to !(laneClosed[k] == true))
    }

    fun filtersFor(projectScope: String): IssueFilters =
        filtersByProject[projectScope] ?: IssueFilters.NONE

    fun toggleFilter(projectScope: String, kind: FilterKind, value: String) {
        val current = filtersFor(projectScope)
        filtersByProject = filtersByProject + (projectScope to toggleFilter(current, kind, value))
    }

    fun clearFilters(projectScope: String) {
        filtersByProject = filtersByProject - projectScope
    }

    /** Last viewed status column on the board for [projectScope], remembered while the app runs. */
    fun boardColumnFor(projectScope: String): String? = boardColumnByScope[projectScope]

    fun selectBoardColumn(projectScope: String, status: String) {
        if (boardColumnByScope[projectScope] != status) {
            boardColumnByScope = boardColumnByScope + (projectScope to status)
        }
    }
}
