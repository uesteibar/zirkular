package com.uesteibar.zirkular.ui.lists

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.session.layoutPrefKey
import com.uesteibar.zirkular.session.sanitizeLayoutForPage
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.daily.availableDailyGroupings
import com.uesteibar.zirkular.ui.daily.defaultDailyGrouping
import java.time.LocalDate

/** Layout of a list-capable page (My issues offers List & Daily; project/all-projects offer List, Board & Daily). */
enum class ProjectLayout(val wire: String, val label: String) {
    List("list", "List"),
    Board("board", "Board"),
    Daily("daily", "Daily"),
}

/**
 * Shared UI state for lists, boards, and Daily views within a session (per-page layout backed by
 * [com.uesteibar.zirkular.session.LayoutStore], grouping, done/canceled toggles, collapsed lanes,
 * Daily day selection & grouping, and per-project filters).
 */
@Stable
class ListsUiState(
    initialLayouts: Map<String, ProjectLayout> = emptyMap(),
    private val onPersistLayout: (pageScope: String, layout: ProjectLayout) -> Unit = { _, _ -> },
    initialShowSubIssues: Boolean = true,
    private val onPersistShowSubIssues: (Boolean) -> Unit = {},
) {
    private var layoutByKey by mutableStateOf(initialLayouts)

    var groupBy by mutableStateOf(Grouping.None)
        private set

    var groupByAll by mutableStateOf(Grouping.Project)
        private set

    var timelineNewestFirst by mutableStateOf(true)
        private set

    /** Project, epic and all-projects pages list sub-issues; one setting for every page, saved on this phone. */
    var showSubIssues by mutableStateOf(initialShowSubIssues)
        private set

    private var showSubIssuesTouched = false

    private var doneOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var canceledOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var laneClosed by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var filtersByProject by mutableStateOf<Map<String, IssueFilters>>(emptyMap())
    private var boardColumnByScope by mutableStateOf<Map<String, String>>(emptyMap())
    private var dailyGroupingByKey by mutableStateOf<Map<String, DailyGrouping>>(emptyMap())
    private var dailyDayByKey by mutableStateOf<Map<String, LocalDate>>(emptyMap())
    private var dailyCompletedOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var previousStatusByIssue by mutableStateOf<Map<String, String>>(emptyMap())

    fun hydrateLayouts(saved: Map<String, ProjectLayout>) {
        if (saved.isEmpty()) return
        // Any in-session edits take precedence over initial load.
        layoutByKey = saved + layoutByKey
    }

    /** Persisted layout for [pageScope] (`my`, `all`, or a `projectId`), defaulting to [ProjectLayout.List]. */
    fun layoutFor(pageScope: String): ProjectLayout {
        val raw = layoutByKey[layoutPrefKey(pageScope)] ?: ProjectLayout.List
        return sanitizeLayoutForPage(raw, pageScope)
    }

    fun selectLayout(pageScope: String, next: ProjectLayout) {
        val clean = sanitizeLayoutForPage(next, pageScope)
        val key = layoutPrefKey(pageScope)
        if (layoutByKey[key] != clean) {
            layoutByKey = layoutByKey + (key to clean)
            onPersistLayout(pageScope, clean)
        }
    }

    fun dailyGroupingFor(pageScope: String, singleProject: Boolean): DailyGrouping {
        val allowed = availableDailyGroupings(singleProject)
        val saved = dailyGroupingByKey[layoutPrefKey(pageScope)]
        return if (saved != null && saved in allowed) saved else defaultDailyGrouping(singleProject)
    }

    fun selectDailyGrouping(pageScope: String, next: DailyGrouping) {
        dailyGroupingByKey = dailyGroupingByKey + (layoutPrefKey(pageScope) to next)
    }

    fun dailySelectedDay(pageScope: String, today: LocalDate): LocalDate =
        dailyDayByKey[layoutPrefKey(pageScope)] ?: today

    fun selectDailyDay(pageScope: String, day: LocalDate) {
        dailyDayByKey = dailyDayByKey + (layoutPrefKey(pageScope) to day)
    }

    /** Advances any screen sitting on [previousToday] when local midnight rolls over to [newToday]. */
    fun onTodayRolledOver(previousToday: LocalDate, newToday: LocalDate) {
        if (previousToday == newToday) return
        val updated = dailyDayByKey.mapValues { (_, day) -> if (day == previousToday) newToday else day }
        if (updated != dailyDayByKey) dailyDayByKey = updated
    }

    fun isDailyCompletedOpen(scope: String, dayIso: String): Boolean =
        dailyCompletedOpen["$scope:$dayIso"] == true

    fun toggleDailyCompleted(scope: String, dayIso: String) {
        val k = "$scope:$dayIso"
        dailyCompletedOpen = dailyCompletedOpen + (k to !(dailyCompletedOpen[k] == true))
    }

    fun rememberStatusBeforeDone(issueKey: String, status: String) {
        previousStatusByIssue = previousStatusByIssue + (issueKey to status)
    }

    fun previousStatusBeforeDone(issueKey: String): String? = previousStatusByIssue[issueKey]

    fun clearPreviousStatus(issueKey: String) {
        previousStatusByIssue = previousStatusByIssue - issueKey
    }

    fun toggleSubIssues() {
        showSubIssues = !showSubIssues
        showSubIssuesTouched = true
        onPersistShowSubIssues(showSubIssues)
    }

    /** Applies a saved value unless this session already toggled the setting. */
    fun hydrateShowSubIssues(saved: Boolean) {
        if (!showSubIssuesTouched) showSubIssues = saved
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
