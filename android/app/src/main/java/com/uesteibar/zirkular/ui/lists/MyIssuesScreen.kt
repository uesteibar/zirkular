package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.daily.DailyActionOverlays
import com.uesteibar.zirkular.ui.daily.DailyCalendarHeader
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.daily.availableDailyGroupings
import com.uesteibar.zirkular.ui.daily.DailyPage
import com.uesteibar.zirkular.ui.daily.OccurrencesFetch
import com.uesteibar.zirkular.ui.daily.buildDailyDayContent
import com.uesteibar.zirkular.ui.daily.mondayOf
import com.uesteibar.zirkular.ui.daily.rememberUpcomingCopies
import com.uesteibar.zirkular.ui.daily.upcomingOnPage
import com.uesteibar.zirkular.ui.daily.dailyIssueListItems
import com.uesteibar.zirkular.ui.daily.openWorkByDay
import com.uesteibar.zirkular.ui.daily.rememberDailyActionController
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.daily.rememberToday
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The `my` tab: issues assigned to the signed-in member, in List or Daily layout,
 * following Linear's anatomy (`f001`–`f012`), `web/src/views/Lists.tsx`, and ZIR-103 Variant D.
 */
@Composable
fun MyIssuesScreen(
    memberId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    writeScope: CoroutineScope,
    uiState: ListsUiState,
    onOpenIssue: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onNewIssue: (dueDate: String?) -> Unit = {},
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
    occurrences: OccurrencesFetch? = null,
    onOpenRecurring: (projectId: String, id: String) -> Unit = { _, _ -> },
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nowMs = rememberNowMs()
    val today = rememberToday { prev, curr -> uiState.onTodayRolledOver(prev, curr) }
    val now = rememberNow()
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    val view = state.view
    val myIssues = remember(view, memberId) {
        issuesOf(view).filter { it.assigneeId == memberId }
    }
    val projects = remember(view, memberId) {
        projectsPersonalFirst(view, memberId)
    }

    val layout = uiState.layoutFor(MY_SCOPE)
    val dailyGrouping = uiState.dailyGroupingFor(MY_SCOPE, singleProject = false)
    val selectedDay = uiState.dailySelectedDay(MY_SCOPE, today)
    val doneOpen = uiState.isDoneOpen(MY_SCOPE)
    val canceledOpen = uiState.isCanceledOpen(MY_SCOPE)

    val topActions = listOf(
        ZkAction(ZkIcons.SquarePen, "New issue") {
            onNewIssue(if (layout == ProjectLayout.Daily) isoDay(selectedDay) else null)
        },
        ZkAction(ZkIcons.Ellipsis, "More") { menuOpen = true },
    )
    val menuOverlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        Box(Modifier.align(Alignment.BottomEnd)) {
            ZkPopoverMenu(expanded = menuOpen, onDismiss = { menuOpen = false }, alignEnd = true) {
                PopoverSectionLabel("Layout")
                PopoverCheckItem(
                    label = "List",
                    icon = ZkIcons.List,
                    checked = layout == ProjectLayout.List,
                    onClick = {
                        uiState.selectLayout(MY_SCOPE, ProjectLayout.List)
                        menuOpen = false
                    },
                )
                PopoverCheckItem(
                    label = "Daily",
                    icon = ZkIcons.CalendarCheck,
                    checked = layout == ProjectLayout.Daily,
                    onClick = {
                        uiState.selectLayout(MY_SCOPE, ProjectLayout.Daily)
                        menuOpen = false
                    },
                )
                if (layout == ProjectLayout.Daily) {
                    ZkPopoverDivider()
                    PopoverSectionLabel("Group by")
                    availableDailyGroupings(singleProject = false).forEach { g ->
                        val icon = when (g) {
                            DailyGrouping.Project -> ZkIcons.Box
                            DailyGrouping.Status -> ZkIcons.CircleDot
                            DailyGrouping.None -> ZkIcons.List
                        }
                        PopoverCheckItem(
                            label = g.label,
                            icon = icon,
                            checked = dailyGrouping == g,
                            onClick = {
                                uiState.selectDailyGrouping(MY_SCOPE, g)
                                menuOpen = false
                            },
                        )
                    }
                }
                ZkPopoverDivider()
                PopoverSectionLabel("Display")
                PopoverCheckItem(
                    label = "Show done issues",
                    icon = null,
                    checked = doneOpen,
                    onClick = { uiState.toggleDone(MY_SCOPE) },
                )
                if (layout == ProjectLayout.List) {
                    PopoverCheckItem(
                        label = "Show canceled issues",
                        icon = null,
                        checked = canceledOpen,
                        onClick = { uiState.toggleCanceled(MY_SCOPE) },
                    )
                }
                if (projects.isNotEmpty()) {
                    ZkPopoverDivider()
                    PopoverSectionLabel("Projects")
                    ZkPopoverItem(
                        label = "All projects",
                        icon = ZkIcons.Kanban,
                        onClick = {
                            menuOpen = false
                            onOpenProject(ALL_SCOPE)
                        },
                    )
                    projects.forEach { project ->
                        PopoverProjectItem(project = project) {
                            menuOpen = false
                            onOpenProject(project.id)
                        }
                    }
                }
            }
        }
    }

    val ready = state.ready || (state.connection != ConnectionState.Connecting && state.connection != ConnectionState.Offline)
    if (ready && layout == ProjectLayout.Daily) {
        val marks = remember(view, memberId) { IssueMarksIndex.build(view, memberId) }
        var shownWeek by remember { mutableStateOf(mondayOf(selectedDay)) }
        val upcoming = rememberUpcomingCopies(
            occurrences, view, state.connection == ConnectionState.Live, shownWeek, selectedDay, today, projectId = null,
        )
        val upcomingByKey = remember(upcoming) { upcoming.associateBy { it.issue.key } }
        val dailyIssues = remember(myIssues, upcoming, memberId) {
            myIssues + upcomingOnPage(upcoming.map { it.issue }, DailyPage.Mine(memberId))
        }
        val openWork = remember(dailyIssues, today, now.zone) { openWorkByDay(dailyIssues, today, now.zone) }
        val dailyContent = remember(dailyIssues, view, memberId, selectedDay, today, now.zone, dailyGrouping, doneOpen) {
            buildDailyDayContent(
                issues = dailyIssues,
                view = view,
                memberId = memberId,
                selectedDay = selectedDay,
                today = today,
                grouping = dailyGrouping,
                showDone = doneOpen,
                zone = now.zone,
            )
        }
        val selectedIso = isoDay(selectedDay)
        val completedOpen = uiState.isDailyCompletedOpen(MY_SCOPE, selectedIso)
        val dailyActions = rememberDailyActionController(
            replica = replica,
            writes = writes,
            toasts = toastState.asToaster(),
            uiState = uiState,
            writeScope = writeScope,
        )

        Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
            ZkLargeTitleScaffold(
                title = "My issues",
                actions = topActions,
                topBarOverlay = menuOverlay,
                pinnedControls = {
                    DailyCalendarHeader(
                        selectedDay = selectedDay,
                        today = today,
                        openWork = openWork,
                        onSelectDay = { uiState.selectDailyDay(MY_SCOPE, it) },
                        onShownWeekChange = { shownWeek = it },
                    )
                },
                contentPadding = pillContentPadding(),
            ) {
                dailyIssueListItems(
                    content = dailyContent,
                    selectedDay = selectedDay,
                    today = today,
                    grouping = dailyGrouping,
                    singleProject = false,
                    completedOpen = completedOpen,
                    onToggleCompleted = { uiState.toggleDailyCompleted(MY_SCOPE, selectedIso) },
                    view = view,
                    me = memberId,
                    marks = marks,
                    nowMs = nowMs,
                    now = now,
                    actions = dailyActions,
                    onOpenIssue = onOpenIssue,
                    highlightedIssueKey = highlightedIssueKey,
                    onIssueLongPress = onIssueLongPress,
                    upcoming = upcomingByKey,
                    onOpenRecurring = onOpenRecurring,
                    showAssignee = false,
                )
            }
            DailyActionOverlays(
                controller = dailyActions,
                view = view,
                today = today,
                writeRefusedReason = state.writeRefusedReason,
            )
        }
        return
    }

    if (ready && myIssues.isNotEmpty()) {
        val marks = remember(view, memberId) { IssueMarksIndex.build(view, memberId) }
        val items = remember(myIssues, doneOpen, canceledOpen, nowMs) {
            buildGroupedListItems(
                issues = myIssues,
                doneOpen = doneOpen,
                canceledOpen = canceledOpen,
                nowMs = nowMs,
            )
        }
        ZkLargeTitleScaffold(
            title = "My issues",
            actions = topActions,
            topBarOverlay = menuOverlay,
            contentPadding = pillContentPadding(),
        ) {
            groupedIssueListItems(
                items = items,
                view = view,
                marks = marks,
                nowMs = nowMs,
                showProjectIcon = true,
                onToggleDone = { uiState.toggleDone(MY_SCOPE) },
                onToggleCanceled = { uiState.toggleCanceled(MY_SCOPE) },
                onToggleLane = {},
                onOpenIssue = onOpenIssue,
                highlightedIssueKey = highlightedIssueKey,
                onIssueLongPress = onIssueLongPress,
            )
        }
        return
    }

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Box(Modifier.fillMaxWidth()) {
            ZkTopBar(title = "My issues", actions = topActions)
            menuOverlay()
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !state.ready && state.connection == ConnectionState.Connecting -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ZkSpinner()
                    }
                }
                !state.ready && state.connection == ConnectionState.Offline -> {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkReplicaOfflineState(
                                state = state,
                                onRetry = { scope.launch { replica.catchUp() } },
                            )
                        }
                        PillClearance()
                    }
                }
                else -> {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkEmptyState(
                                icon = ZkIcons.UserRound,
                                title = "No issues assigned to you",
                                message = "Issues assigned to you show up here.",
                            )
                        }
                        PillClearance()
                    }
                }
            }
        }
    }
}
