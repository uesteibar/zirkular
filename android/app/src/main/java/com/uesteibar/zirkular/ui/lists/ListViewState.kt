package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.session.layoutPrefKey
import com.uesteibar.zirkular.session.sanitizeLayoutForPage
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.daily.availableDailyGroupings
import com.uesteibar.zirkular.ui.daily.defaultDailyGrouping
import com.uesteibar.zirkular.ui.views.ViewChanges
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

    /** What you changed in saved views and did not save. */
    val views = ViewChanges()

    /** A view that opens with its form, asked for from another page of its project. */
    var viewToEdit by mutableStateOf<String?>(null)

    /** Project and all-projects pages list sub-issues; one setting for every page, saved on this phone. */
    var showSubIssues by mutableStateOf(initialShowSubIssues)
        private set

    private var showSubIssuesTouched = false

    private var doneOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var canceledOpen by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var laneClosed by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var filtersByProject by mutableStateOf<Map<String, List<ViewFilter>>>(emptyMap())
    private var doneFolded by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private val pillScrolls = HashMap<String, ScrollState>()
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

    /** [asked]: a filter names the done issues, so they are open until you close them. */
    fun isDailyCompletedOpen(scope: String, dayIso: String, asked: Boolean = false): Boolean =
        dailyCompletedOpen["$scope:$dayIso"] ?: asked

    fun toggleDailyCompleted(scope: String, dayIso: String, asked: Boolean = false) {
        dailyCompletedOpen = dailyCompletedOpen + ("$scope:$dayIso" to !isDailyCompletedOpen(scope, dayIso, asked))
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

    fun groupingFor(onAll: Boolean): Grouping {
        val raw = if (onAll) groupByAll else groupBy
        val allowed = availableGroupings(onAll)
        return if (raw in allowed) raw else allowed.first()
    }

    fun isDoneOpen(scope: String): Boolean = doneOpen[doneKey(scope)] == true

    fun toggleDone(scope: String) {
        val k = doneKey(scope)
        doneOpen = doneOpen + (k to !(doneOpen[k] == true))
    }

    /** The Done group as its header left it, where that is not the setting itself: null while nobody touched it. */
    fun doneFold(scope: String): Boolean? = doneFolded[scope]

    fun foldDone(scope: String, folded: Boolean?) {
        doneFolded = if (folded == null) doneFolded - scope else doneFolded + (scope to folded)
    }

    /** Where a project's row of pills is scrolled to: each pill is a page of its own, and the row stays put. */
    fun pillScroll(projectId: String): ScrollState = pillScrolls.getOrPut(projectId) { ScrollState(0) }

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

    /** The filters of All issues last as long as the app does. */
    fun filtersFor(projectScope: String): List<ViewFilter> = filtersByProject[projectScope].orEmpty()

    fun setFilters(projectScope: String, filters: List<ViewFilter>) {
        filtersByProject = if (filters.isEmpty()) filtersByProject - projectScope else filtersByProject + (projectScope to filters)
    }

    /** Last viewed status column on the board for [projectScope], remembered while the app runs. */
    fun boardColumnFor(projectScope: String): String? = boardColumnByScope[projectScope]

    fun selectBoardColumn(projectScope: String, status: String) {
        if (boardColumnByScope[projectScope] != status) {
            boardColumnByScope = boardColumnByScope + (projectScope to status)
        }
    }
}
