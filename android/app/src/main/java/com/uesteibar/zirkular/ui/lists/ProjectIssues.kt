package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Drop
import com.uesteibar.zirkular.replica.FilterReading
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.daily.DailyActionController
import com.uesteibar.zirkular.ui.daily.DailyCalendarHeader
import com.uesteibar.zirkular.ui.daily.DailyDayContent
import com.uesteibar.zirkular.ui.daily.DailyPage
import com.uesteibar.zirkular.ui.daily.UpcomingIssue
import com.uesteibar.zirkular.ui.daily.buildDailyDayContent
import com.uesteibar.zirkular.ui.daily.dailyIssueListItems
import com.uesteibar.zirkular.ui.daily.mondayOf
import com.uesteibar.zirkular.ui.daily.openWorkByDay
import com.uesteibar.zirkular.ui.daily.rememberUpcomingCopies
import com.uesteibar.zirkular.ui.daily.upcomingOnPage
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.projects.EpicMenuButton
import com.uesteibar.zirkular.ui.projects.EpicProgressMark
import com.uesteibar.zirkular.ui.projects.ProjectManagementState
import com.uesteibar.zirkular.ui.projects.handleEpicMenuAction
import com.uesteibar.zirkular.ui.projects.progressOf
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate
import kotlinx.coroutines.launch

/* The issues of a project page, in the layout it has: one scrolling surface with the title, under the pinned pills. */

/** What each layout draws its rows with. */
class IssueRows(
    val marks: IssueMarksIndex,
    val nowMs: Long,
    val today: LocalDate,
    val daily: DailyActionController,
    val hold: RowHold,
    val epicLaneEnd: EpicLaneEnd?,
)

/** The page's day in Daily: what is on it, and the week its calendar shows. */
private class DayOnPage(
    val content: DailyDayContent,
    val openWork: Map<String, Int>,
    val upcoming: Map<String, UpcomingIssue>,
    val selected: LocalDate,
    val shownWeek: MutableState<LocalDate>,
)

@Composable
fun ProjectIssues(
    page: ProjectPage,
    tools: ProjectTools,
    nav: ProjectNav,
    rows: IssueRows,
    top: ProjectTopBar,
    listState: LazyListState,
    pills: @Composable () -> Unit,
) {
    val layout = page.settings.display.layout
    val day = if (layout == ProjectLayout.Daily) rememberDayOnPage(page, tools, rows.today) else null
    val list = if (layout == ProjectLayout.List) rememberListItems(page, rows.nowMs) else emptyList()
    val pinnedPx = remember { mutableIntStateOf(0) }
    val collapseTitleFirst = remember(listState) { CollapseTitleFirst(listState) }
    val drop = rememberBoardDrop(tools)
    ZkLargeTitleScaffold(
        compactTitle = { ProjectCompactTitle(page.project) },
        largeTitle = { ProjectHeader(page.project) },
        onBack = nav.back,
        actions = top.actions,
        topBarOverlay = top.popovers,
        pinnedControls = {
            Column(Modifier.onSizeChanged { pinnedPx.intValue = it.height }) {
                pills()
                if (day != null) DayCalendar(page, day, rows.today)
            }
        },
        listState = listState,
        contentPadding = if (layout == ProjectLayout.Board && page.issues.isNotEmpty()) PaddingValues(0.dp) else pillContentPadding(),
    ) {
        when {
            day != null -> dayItems(page, day, rows, nav)
            page.issues.isEmpty() -> item(key = "empty-state", contentType = "empty") { NoIssues(page) }
            layout == ProjectLayout.Board -> item(key = BOARD_ITEM_KEY, contentType = BOARD_ITEM_TYPE) {
                Column(Modifier.boardHeight(this, listState, pinnedPx).fillMaxWidth().nestedScroll(collapseTitleFirst)) {
                    PageNote(page)
                    PageBoard(page, tools, nav, rows, drop, Modifier.weight(1f))
                }
            }
            else -> listRows(page, list, rows, nav)
        }
    }
}

/**
 * As tall as the list under the pinned tabs and their hairline, so the list scrolls exactly the large title away and
 * the board then fills the rest of the screen.
 */
@Composable
private fun Modifier.boardHeight(item: LazyItemScope, list: LazyListState, pinnedPx: MutableIntState): Modifier {
    val viewportPx = list.layoutInfo.viewportSize.height
    if (viewportPx <= 0) return with(item) { fillParentMaxHeight() }
    val boardPx = (viewportPx - pinnedPx.intValue - HAIRLINE_PX).coerceAtLeast(0)
    return height(with(LocalDensity.current) { boardPx.toDp() })
}

@Composable
private fun PageNote(page: ProjectPage) =
    ZkWriteDisabledNote(page.state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp))

@Composable
private fun LazyItemScope.NoIssues(page: ProjectPage) {
    val settings = page.settings
    Box(Modifier.fillParentMaxHeight(0.65f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        when {
            settings.filters.isEmpty() -> ZkEmptyState(ZkIcons.ListTodo, "No issues here", message = "Issues in this project will show up here.")
            page.saved != null -> ZkEmptyState(ZkIcons.Funnel, NO_MATCH, message = "Nothing passes the filters of this view now.")
            else -> ZkEmptyState(
                icon = ZkIcons.Funnel,
                title = NO_MATCH,
                message = "Try adjusting or clearing your filters.",
                actionLabel = "Clear filters",
                onAction = { settings.filter { emptyList() } },
            )
        }
    }
}

@Composable
private fun rememberListItems(page: ProjectPage, nowMs: Long): List<GroupedListItem> {
    val display = page.settings.display
    val by = display.grouping
    val view = page.replica
    val lanes = remember(view, page.projectId, page.issues, by, page.me, display.canceledOpen) {
        if (by == Grouping.None) null else laneDefs(view, page.projectId, page.issues, by, page.me, includeCanceled = display.canceledOpen)
    }
    return remember(page.issues, display, nowMs, lanes, page.foldScope) {
        buildGroupedListItems(
            issues = page.issues,
            doneOpen = display.doneOpen,
            canceledOpen = display.canceledOpen,
            nowMs = nowMs,
            lanes = lanes,
            grouping = by,
            isLaneClosed = { page.ui.isLaneClosed(page.foldScope, by, it) },
            canceledCloses = !display.canceledAsked,
        )
    }
}

private fun LazyListScope.listRows(page: ProjectPage, items: List<GroupedListItem>, rows: IssueRows, nav: ProjectNav) {
    val by = page.settings.display.grouping
    groupedIssueListItems(
        items = items,
        view = page.replica,
        marks = rows.marks,
        nowMs = rows.nowMs,
        showProjectIcon = page.onAll && by != Grouping.Project,
        onToggleDone = page.settings::foldDone,
        onToggleCanceled = page.settings::toggleCanceled,
        onToggleLane = { page.ui.toggleLane(page.foldScope, by, it) },
        onOpenIssue = nav.issue,
        highlightedIssueKey = rows.hold.highlightedKey,
        onIssueLongPress = rows.hold.onHold,
        epicLaneEnd = rows.epicLaneEnd,
    )
}

/** Sends what a drag on the board ends in. */
@Composable
private fun rememberBoardDrop(tools: ProjectTools): (String, Drop, Boolean) -> Unit {
    val scope = rememberCoroutineScope()
    return remember(tools, scope) {
        { issueKey, drop, collapsedDone ->
            scope.launch {
                when (val result = tools.writes.moveIssue(issueKey, drop)) {
                    is WriteResult.Ok -> if (collapsedDone) tools.toasts.show("$issueKey moved to Done", icon = ZkIcons.Check)
                    is WriteResult.Refused -> tools.toasts.show(result.message, icon = ZkIcons.X)
                }
            }
        }
    }
}

@Composable
private fun PageBoard(
    page: ProjectPage,
    tools: ProjectTools,
    nav: ProjectNav,
    rows: IssueRows,
    onDrop: (String, Drop, Boolean) -> Unit,
    modifier: Modifier,
) {
    val display = page.settings.display
    val by = display.grouping
    val scope = page.foldScope
    ProjectBoard(
        projectId = page.projectId,
        scope = scope,
        issues = page.issues,
        view = page.replica,
        me = page.me,
        by = by,
        nowMs = rows.nowMs,
        doneOpen = display.doneOpen,
        canceledOpen = display.canceledOpen,
        isLaneClosed = { page.ui.isLaneClosed(scope, by, it) },
        onToggleDone = page.settings::foldDone,
        onToggleCanceled = page.settings::toggleCanceled.takeIf { !display.canceledAsked },
        onToggleLane = { page.ui.toggleLane(scope, by, it) },
        onOpenIssue = nav.issue,
        writeRefusedReason = page.state.writeRefusedReason,
        onDrop = onDrop,
        onRefused = { message, locked -> tools.toasts.show(message, icon = if (locked) ZkIcons.Lock else ZkIcons.WifiOff) },
        initialColumnStatus = page.ui.boardColumnFor(scope),
        onColumnChanged = { page.ui.selectBoardColumn(scope, it) },
        highlightedIssueKey = rows.hold.highlightedKey,
        onIssueLongPress = rows.hold.onHold,
        epicLaneEnd = rows.epicLaneEnd,
        modifier = modifier,
    )
}

@Composable
private fun rememberDayOnPage(page: ProjectPage, tools: ProjectTools, today: LocalDate): DayOnPage {
    val view = page.replica
    val display = page.settings.display
    val zone = page.now.zone
    val selected = page.ui.dailySelectedDay(page.projectScope, today)
    val shownWeek = remember { mutableStateOf(mondayOf(selected)) }
    val upcoming = rememberUpcomingCopies(
        fetch = tools.occurrences,
        view = view,
        live = page.state.connection == ConnectionState.Live,
        shownWeek = shownWeek.value,
        selectedDay = selected,
        today = today,
        projectId = page.projectId,
    )
    val filters = page.settings.filters
    val issues = remember(page.issues, upcoming, page.projectId, filters, page.now, page.me) {
        val reading = FilterReading(page.me, page.now)
        val at = page.projectId?.let(DailyPage::Project) ?: DailyPage.All
        page.issues + upcomingOnPage(upcoming.map { it.issue }, at).filter { reading.passes(it, filters) }
    }
    val openWork = remember(issues, today, zone) { openWorkByDay(issues, today, zone) }
    val showDone = display.showDone || display.doneAsked
    val content = remember(issues, view, page.me, selected, today, zone, display.dailyGrouping, showDone) {
        buildDailyDayContent(issues, view, page.me, selected, today, display.dailyGrouping, showDone, zone)
    }
    return DayOnPage(content, openWork, remember(upcoming) { upcoming.associateBy { it.issue.key } }, selected, shownWeek)
}

@Composable
private fun DayCalendar(page: ProjectPage, day: DayOnPage, today: LocalDate) {
    var shownWeek by day.shownWeek
    DailyCalendarHeader(
        selectedDay = day.selected,
        today = today,
        openWork = day.openWork,
        onSelectDay = { page.ui.selectDailyDay(page.projectScope, it) },
        onShownWeekChange = { shownWeek = it },
    )
}

private fun LazyListScope.dayItems(page: ProjectPage, day: DayOnPage, rows: IssueRows, nav: ProjectNav) {
    val iso = isoDay(day.selected)
    val asked = page.settings.display.doneAsked
    if (page.state.pageWriteNote != null) item(key = "daily:offline-note", contentType = "note") { PageNote(page) }
    dailyIssueListItems(
        content = day.content,
        selectedDay = day.selected,
        today = rows.today,
        grouping = page.settings.display.dailyGrouping,
        singleProject = !page.onAll,
        completedOpen = page.ui.isDailyCompletedOpen(page.foldScope, iso, asked),
        onToggleCompleted = { page.ui.toggleDailyCompleted(page.foldScope, iso, asked) },
        view = page.replica,
        me = page.me,
        marks = rows.marks,
        nowMs = rows.nowMs,
        now = page.now,
        actions = rows.daily,
        onOpenIssue = nav.issue,
        highlightedIssueKey = rows.hold.highlightedKey,
        onIssueLongPress = rows.hold.onHold,
        upcoming = day.upcoming,
        onOpenRecurring = nav.recurrence,
    )
}

/** How far along a group's epic is, and its menu. */
fun epicLaneEnd(page: ProjectPage, tools: ProjectTools, nav: ProjectNav, mgmt: ProjectManagementState): EpicLaneEnd = { epicId ->
    page.replica.epics[epicId]?.let { epic ->
        EpicProgressMark(remember(page.replica, epic) { progressOf(page.replica, epic) })
        EpicMenuButton(epic, inAList = true, page.state.writeRefusedReason) { action ->
            handleEpicMenuAction(action, epic, tools.replica.state.value.view, mgmt, tools.actions, onShowOnly = { nav.epic(epic.id) })
        }
    }
}

private const val NO_MATCH = "No matching issues"
private const val BOARD_ITEM_KEY = "project-board"
private const val BOARD_ITEM_TYPE = "board"

// The scaffold's hairline under the pinned controls is one pixel tall.
private const val HAIRLINE_PX = 1

/**
 * Board columns scroll inside the large-title list. Scrolling a column up takes the large title away
 * first, as the list does; scrolling down reaches the column's top first and then brings the title
 * back, because the list takes what the column leaves over.
 */
private class CollapseTitleFirst(private val list: LazyListState) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0f) return Offset.Zero
        val consumed = list.dispatchRawDelta(-available.y)
        return Offset(0f, -consumed)
    }
}
