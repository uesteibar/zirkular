package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.epicProgress
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.ui.newissue.sheetStatus
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSegmentedTabs
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.daily.DailyActionOverlays
import com.uesteibar.zirkular.ui.daily.DailyCalendarHeader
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
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.codeCopier
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.projects.EpicPageBanner
import com.uesteibar.zirkular.ui.projects.ProjectActions
import com.uesteibar.zirkular.ui.projects.ProjectManagementOverlays
import com.uesteibar.zirkular.ui.projects.ProjectPageMenu
import com.uesteibar.zirkular.ui.projects.rememberProjectManagementState
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The project and epic screen (`project/{id}`, `project/{id}/epic/{epicId}`, and `project/all`):
 * - Linear's project anatomy (`f001.png`): back + top-right cluster, project key/breadcrumb kicker,
 *   project icon + title, segmented epic tabs with integrated filter button.
 * - List and Board layouts, switched from the Display popover (layout, grouping
 *   none/epic/assignee/project, show/hide Done and Canceled).
 * - Multi-select filter picker and removable filter chips for epic, assignee, and label.
 * - Long-press board drag-and-drop with haptic tick, optimistic rank/PATCH, rollback, and
 *   agent ownership refusal.
 */
@Composable
fun ProjectScreen(
    projectId: String,
    epicId: String?,
    memberId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    uiState: ListsUiState,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onSelectEpic: (String?) -> Unit,
    onToast: (String, ImageVector?) -> Unit,
    onNewIssue: (dueDate: String?, status: String?) -> Unit = { _, _ -> },
    toastState: ZkToastState? = null,
    writeScope: CoroutineScope? = null,
    onOpenProjectAgents: (String) -> Unit = {},
    onOpenArchivedEpics: (String) -> Unit = {},
    onOpenRecurring: (String) -> Unit = {},
    onTransferProject: ((String) -> Unit)? = null,
    onProjectDeleted: () -> Unit = onBack,
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
    occurrences: OccurrencesFetch? = null,
    onOpenRecurrence: (projectId: String, id: String) -> Unit = { _, _ -> },
    onOpenMember: (String) -> Unit = {},
    onOpenProject: (String) -> Unit = {},
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nowMs = rememberNowMs()
    val today = rememberToday { prev, curr -> uiState.onTodayRolledOver(prev, curr) }
    val now = rememberNow()
    val effectiveWriteScope = writeScope ?: scope
    val projectActions = remember(writes, toastState, effectiveWriteScope) {
        toastState?.let { ProjectActions(writes, it, effectiveWriteScope) }
    }
    val mgmt = rememberProjectManagementState()
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    // Files belong to issues, so a description has no picture to open.
    val descriptionLinks = MarkdownLinks(
        onMember = onOpenMember,
        onProject = onOpenProject,
        onIssue = onOpenIssue,
        onUrl = { runCatching { uri.openUri(it) } },
        onPicture = {},
        onCode = codeCopier(context) { onToast(it, null) },
    )

    var displayOpen by rememberSaveable { mutableStateOf(false) }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    var moreMenuOpen by rememberSaveable { mutableStateOf(false) }

    fun showToast(text: String, icon: ImageVector? = null) {
        onToast(text, icon)
    }

    val onAll = projectId == ALL_SCOPE
    val view = state.view
    val project = if (onAll) null else view.projects[projectId]
    val epic = if (!onAll && !epicId.isNullOrEmpty()) view.epics[epicId] else null
    val onEpic = epic != null

    val epics = remember(view, projectId, onAll) {
        if (onAll) emptyList() else projectEpics(view, projectId)
    }
    val everyIssue = remember(view, projectId, epicId, onAll) {
        if (onAll) issuesOf(view) else projectIssues(view, projectId, epicId)
    }

    val filterScope = if (onAll) ALL_SCOPE else projectId
    val viewScope = if (onAll) ALL_SCOPE else projectId + (epicId.orEmpty())
    val rawFilters = uiState.filtersFor(filterScope)
    val effectiveFilters = if (onEpic) rawFilters.withoutEpic() else rawFilters
    val showSubIssues = uiState.showSubIssues
    val issues = remember(everyIssue, effectiveFilters, showSubIssues, view.links) {
        val filtered = applyFilters(everyIssue, effectiveFilters)
        if (showSubIssues) filtered else withoutSubIssues(filtered, view.links)
    }

    val layoutScope = if (onAll) ALL_SCOPE else projectId
    val layout = uiState.layoutFor(layoutScope)
    val groupings = availableGroupings(onAll = onAll, onEpic = onEpic)
    val activeGrouping = uiState.groupingFor(onAll = onAll, onEpic = onEpic)
    val dailyGroupings = availableDailyGroupings(singleProject = !onAll)
    val activeDailyGrouping = uiState.dailyGroupingFor(layoutScope, singleProject = !onAll)
    val selectedDay = uiState.dailySelectedDay(layoutScope, today)
    val doneOpen = uiState.isDoneOpen(viewScope)
    val canceledOpen = uiState.isCanceledOpen(viewScope)

    // Tabs: All issues + active epics (+ current archived epic if viewing one).
    val tabs: List<Pair<String?, String>> = remember(epics, epic, onAll) {
        if (onAll) {
            listOf(null to "All issues")
        } else {
            val base = listOf<Pair<String?, String>>(null to "All issues") + epics.map { it.id to it.name }
            if (epic != null && epic.archived) base + (epic.id to epic.name) else base
        }
    }
    val selectedTab = tabs.indexOfFirst { it.first == epicId }.coerceAtLeast(0)
    val listState = rememberSaveable(projectId, epicId, saver = LazyListState.Saver) { LazyListState() }

    val isReady = (state.ready || (state.connection != ConnectionState.Connecting && state.connection != ConnectionState.Offline)) &&
        (onAll || (project != null && (epicId.isNullOrEmpty() || epic != null)))

    val topActions = buildList {
        add(
            ZkAction(ZkIcons.SquarePen, "New issue") {
                val boardShown = isReady && layout == ProjectLayout.Board && issues.isNotEmpty()
                onNewIssue(
                    if (layout == ProjectLayout.Daily) isoDay(selectedDay) else null,
                    sheetStatus(uiState.boardColumnFor(filterScope).takeIf { boardShown }),
                )
            },
        )
        add(ZkAction(ZkIcons.SlidersHorizontal, "Display") { displayOpen = true })
        if (!onAll && project != null && projectActions != null) {
            add(ZkAction(ZkIcons.Ellipsis, if (onEpic) "Epic menu" else "Project menu") { moreMenuOpen = true })
        }
    }

    val topBarPopovers: @Composable BoxScope.() -> Unit = {
        Box(Modifier.align(Alignment.BottomEnd)) {
            DisplayPopoverMenu(
                expanded = displayOpen,
                onDismiss = { displayOpen = false },
                layout = layout,
                onSelectLayout = { uiState.selectLayout(layoutScope, it) },
                groupings = groupings,
                activeGrouping = activeGrouping,
                onSelectGrouping = { uiState.selectGrouping(onAll, it) },
                doneOpen = doneOpen,
                onToggleDone = { uiState.toggleDone(viewScope) },
                canceledOpen = canceledOpen,
                onToggleCanceled = { uiState.toggleCanceled(viewScope) },
                showSubIssues = showSubIssues,
                onToggleSubIssues = { uiState.toggleSubIssues() },
                dailyGroupings = dailyGroupings,
                activeDailyGrouping = activeDailyGrouping,
                onSelectDailyGrouping = { uiState.selectDailyGrouping(layoutScope, it) },
            )
            if (!onAll && project != null && projectActions != null) {
                ProjectPageMenu(
                    expanded = moreMenuOpen,
                    onDismiss = { moreMenuOpen = false },
                    replica = view,
                    project = project,
                    epic = epic,
                    me = view.members[memberId],
                    writeRefusedReason = state.writeRefusedReason,
                    mgmt = mgmt,
                    actions = projectActions,
                    onOpenProjectAgents = onOpenProjectAgents,
                    onOpenArchivedEpics = onOpenArchivedEpics,
                    onOpenRecurring = onOpenRecurring,
                    onTransferProject = onTransferProject,
                    onLeaveEpic = { onSelectEpic(null) },
                )
            }
        }
    }

    val tabRowAndFilters: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            // Segmented tabs (All issues + epics) with Linear's integrated Filter button
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = ZkDimens.page, end = ZkDimens.page, top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkSegmentedTabs(
                    tabs = tabs.map { it.second },
                    selected = selectedTab,
                    onSelect = { idx ->
                        val targetEpic = tabs.getOrNull(idx)?.first
                        if (targetEpic != epicId) onSelectEpic(targetEpic)
                    },
                    trailingIcon = ZkIcons.Funnel,
                    trailingLabel = "Filter",
                    onTrailing = { filterOpen = true },
                )
                if (!onAll && project != null && projectActions != null) {
                    Spacer(Modifier.width(6.dp))
                    ZkIconButton(
                        icon = ZkIcons.Plus,
                        contentDescription = "New epic",
                        onClick = { mgmt.creatingEpicProjectId = project.id },
                        look = ZkButtonLook.Plain,
                        size = 32.dp,
                        iconSize = 16.dp,
                        enabled = state.writeRefusedReason == null,
                    )
                }
            }

            // Active removable filter chips
            ActiveFilterChipsRow(
                selected = effectiveFilters,
                view = view,
                includeEpic = !onEpic && !onAll,
                onRemove = { kind, value -> uiState.toggleFilter(filterScope, kind, value) },
                onClear = { uiState.clearFilters(filterScope) },
            )
        }
    }

    // The board as one item of the large-title list: its columns scroll the title away first (ZIR-129).
    val board: @Composable (Modifier) -> Unit = { boardModifier ->
        ProjectBoard(
            projectId = if (onAll) null else projectId,
            scope = viewScope,
            issues = issues,
            view = view,
            me = memberId,
            by = activeGrouping,
            hideEpic = onEpic,
            nowMs = nowMs,
            doneOpen = doneOpen,
            canceledOpen = canceledOpen,
            isLaneClosed = { laneId -> uiState.isLaneClosed(viewScope, activeGrouping, laneId) },
            onToggleDone = { uiState.toggleDone(viewScope) },
            onToggleCanceled = { uiState.toggleCanceled(viewScope) },
            onToggleLane = { laneId -> uiState.toggleLane(viewScope, activeGrouping, laneId) },
            onOpenIssue = onOpenIssue,
            writeRefusedReason = state.writeRefusedReason,
            onDrop = { issueKey, drop, collapsedDone ->
                scope.launch {
                    when (val result = writes.moveIssue(issueKey, drop)) {
                        is WriteResult.Ok -> {
                            if (collapsedDone) {
                                showToast("$issueKey moved to Done", ZkIcons.Check)
                            }
                        }
                        is WriteResult.Refused -> {
                            showToast(result.message, ZkIcons.X)
                        }
                    }
                }
            },
            onRefused = { message, locked ->
                showToast(message, if (locked) ZkIcons.Lock else ZkIcons.WifiOff)
            },
            initialColumnStatus = uiState.boardColumnFor(filterScope),
            onColumnChanged = { status -> uiState.selectBoardColumn(filterScope, status) },
            highlightedIssueKey = highlightedIssueKey,
            onIssueLongPress = onIssueLongPress,
            modifier = boardModifier,
        )
    }
    var pinnedControlsPx by remember { mutableIntStateOf(0) }
    val collapseTitleFirst = remember(listState) { CollapseTitleFirst(listState) }

    val fallbackToaster = remember(onToast) {
        object : Toaster {
            override fun show(message: String, undo: (() -> Unit)?) = onToast(message, null)
        }
    }
    val dailyToaster = toastState?.asToaster() ?: fallbackToaster
    val dailyActions = rememberDailyActionController(
        replica = replica,
        writes = writes,
        toasts = dailyToaster,
        uiState = uiState,
        writeScope = effectiveWriteScope,
    )

    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        if (isReady && (layout != ProjectLayout.Board || issues.isNotEmpty())) {
            val marks = remember(view, memberId) { IssueMarksIndex.build(view, memberId) }
            var shownWeek by remember { mutableStateOf(mondayOf(selectedDay)) }
            val upcoming = rememberUpcomingCopies(
                fetch = if (layout == ProjectLayout.Daily) occurrences else null,
                view = view,
                live = state.connection == ConnectionState.Live,
                shownWeek = shownWeek,
                selectedDay = selectedDay,
                today = today,
                projectId = if (onAll) null else projectId,
            )
            val upcomingByKey = remember(upcoming) { upcoming.associateBy { it.issue.key } }
            val dailyIssues = remember(issues, upcoming, onAll, projectId, epicId, effectiveFilters) {
                val page = if (onAll) DailyPage.All else DailyPage.Project(projectId, epicId?.takeIf { it.isNotEmpty() })
                issues + upcomingOnPage(upcoming.map { it.issue }, page, effectiveFilters)
            }
            val openWork = remember(dailyIssues, today, now.zone, layout) {
                if (layout == ProjectLayout.Daily) openWorkByDay(dailyIssues, today, now.zone) else emptyMap()
            }
            val dailyContent = remember(dailyIssues, view, memberId, selectedDay, today, now.zone, activeDailyGrouping, doneOpen, layout) {
                if (layout == ProjectLayout.Daily) {
                    buildDailyDayContent(
                        issues = dailyIssues,
                        view = view,
                        memberId = memberId,
                        selectedDay = selectedDay,
                        today = today,
                        grouping = activeDailyGrouping,
                        showDone = doneOpen,
                        zone = now.zone,
                    )
                } else {
                    null
                }
            }
            val selectedIso = isoDay(selectedDay)
            val dailyCompletedOpen = uiState.isDailyCompletedOpen(viewScope, selectedIso)
            val listLanes = remember(view, projectId, onAll, issues, activeGrouping, memberId, canceledOpen) {
                if (activeGrouping == Grouping.None) {
                    null
                } else {
                    laneDefs(
                        r = view,
                        projectId = if (onAll) null else projectId,
                        issues = issues,
                        by = activeGrouping,
                        me = memberId,
                        includeCanceled = canceledOpen,
                    )
                }
            }
            val listItems = remember(issues, doneOpen, canceledOpen, nowMs, listLanes, activeGrouping, viewScope) {
                buildGroupedListItems(
                    issues = issues,
                    doneOpen = doneOpen,
                    canceledOpen = canceledOpen,
                    nowMs = nowMs,
                    lanes = listLanes,
                    grouping = activeGrouping,
                    isLaneClosed = { laneId -> uiState.isLaneClosed(viewScope, activeGrouping, laneId) },
                )
            }
            ZkLargeTitleScaffold(
                compactTitle = {
                    ProjectCompactTitle(
                        onAll = onAll,
                        project = project,
                        epic = epic,
                    )
                },
                largeTitle = {
                    Column(Modifier.fillMaxWidth()) {
                        ProjectHeader(
                            onAll = onAll,
                            project = project,
                            epic = epic,
                            epicIssues = if (onEpic) everyIssue else emptyList(),
                            onBackToProject = { onSelectEpic(null) },
                        )
                        if (epic != null && projectActions != null) {
                            EpicPageBanner(
                                epic = epic,
                                replica = view,
                                credentials = replica.activeSession()?.credentials,
                                links = descriptionLinks,
                                writeRefusedReason = state.writeRefusedReason,
                                onUnarchive = { projectActions.toggleEpicArchived(epic) },
                                onEditDescription = { mgmt.describingEpicId = epic.id },
                            )
                        }
                    }
                },
                onBack = onBack,
                actions = topActions,
                topBarOverlay = topBarPopovers,
                pinnedControls = {
                    Column(Modifier.onSizeChanged { pinnedControlsPx = it.height }) {
                        tabRowAndFilters()
                        if (layout == ProjectLayout.Daily) {
                            DailyCalendarHeader(
                                selectedDay = selectedDay,
                                today = today,
                                openWork = openWork,
                                onSelectDay = { uiState.selectDailyDay(layoutScope, it) },
                                onShownWeekChange = { shownWeek = it },
                            )
                        }
                    }
                },
                listState = listState,
                contentPadding = if (layout == ProjectLayout.Board) PaddingValues(0.dp) else pillContentPadding(),
            ) {
                if (layout == ProjectLayout.Board) {
                    item(key = BOARD_ITEM_KEY, contentType = BOARD_ITEM_TYPE) {
                        // As tall as the list under the pinned tabs and their hairline, so the list scrolls
                        // exactly the large title away and the board then fills the rest of the screen.
                        val viewportPx = listState.layoutInfo.viewportSize.height
                        val sized = if (viewportPx > 0) {
                            val boardPx = (viewportPx - pinnedControlsPx - HAIRLINE_PX).coerceAtLeast(0)
                            Modifier.height(with(LocalDensity.current) { boardPx.toDp() })
                        } else {
                            Modifier.fillParentMaxHeight()
                        }
                        Column(sized.fillMaxWidth().nestedScroll(collapseTitleFirst)) {
                            if (state.pageWriteNote != null) {
                                Box(Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp)) {
                                    ZkWriteDisabledNote(state.pageWriteNote)
                                }
                            }
                            board(Modifier.weight(1f))
                        }
                    }
                } else if (layout == ProjectLayout.Daily && dailyContent != null) {
                    if (state.pageWriteNote != null) {
                        item(key = "daily:offline-note", contentType = "note") {
                            Box(Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp)) {
                                ZkWriteDisabledNote(state.pageWriteNote)
                            }
                        }
                    }
                    dailyIssueListItems(
                        content = dailyContent,
                        selectedDay = selectedDay,
                        today = today,
                        grouping = activeDailyGrouping,
                        singleProject = !onAll,
                        completedOpen = dailyCompletedOpen,
                        onToggleCompleted = { uiState.toggleDailyCompleted(viewScope, selectedIso) },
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
                        onOpenRecurring = onOpenRecurrence,
                    )
                } else if (issues.isEmpty()) {
                    val filtered = hasFilters(effectiveFilters, includeEpic = !onEpic && !onAll)
                    item(key = "empty-state", contentType = "empty") {
                        Box(
                            Modifier.fillParentMaxHeight(0.65f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (filtered) {
                                ZkEmptyState(
                                    icon = ZkIcons.Funnel,
                                    title = "No matching issues",
                                    message = "Try adjusting or clearing your filters.",
                                    actionLabel = "Clear filters",
                                    onAction = { uiState.clearFilters(filterScope) },
                                )
                            } else {
                                ZkEmptyState(
                                    icon = ZkIcons.ListTodo,
                                    title = "No issues here",
                                    message = "Issues in this project will show up here.",
                                )
                            }
                        }
                    }
                } else {
                    groupedIssueListItems(
                        items = listItems,
                        view = view,
                        marks = marks,
                        nowMs = nowMs,
                        showProjectIcon = onAll && activeGrouping != Grouping.Project,
                        onToggleDone = { uiState.toggleDone(viewScope) },
                        onToggleCanceled = { uiState.toggleCanceled(viewScope) },
                        onToggleLane = { laneId -> uiState.toggleLane(viewScope, activeGrouping, laneId) },
                        onOpenIssue = onOpenIssue,
                        highlightedIssueKey = highlightedIssueKey,
                        onIssueLongPress = onIssueLongPress,
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth()) {
                    ZkTopBar(
                        onBack = onBack,
                        actions = topActions,
                    )
                    topBarPopovers()
                }

                when {
                    !state.ready && state.connection == ConnectionState.Connecting -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkSpinner()
                        }
                    }
                    !state.ready && state.connection == ConnectionState.Offline -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkReplicaOfflineState(
                                state = state,
                                onRetry = { scope.launch { replica.catchUp() } },
                            )
                        }
                        PillClearance()
                    }
                    !onAll && (project == null || (!epicId.isNullOrEmpty() && epic == null)) -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkEmptyState(
                                icon = ZkIcons.Box,
                                title = if (project == null) "Project not found" else "Epic not found",
                                message = "It may have been deleted or you no longer have access.",
                                actionLabel = "Go back",
                                onAction = onBack,
                            )
                        }
                        PillClearance()
                    }
                    else -> {
                        ProjectHeader(
                            onAll = onAll,
                            project = project,
                            epic = epic,
                            epicIssues = if (onEpic) everyIssue else emptyList(),
                            onBackToProject = { onSelectEpic(null) },
                        )

                        if (epic != null && projectActions != null) {
                            EpicPageBanner(
                                epic = epic,
                                replica = view,
                                credentials = replica.activeSession()?.credentials,
                                links = descriptionLinks,
                                writeRefusedReason = state.writeRefusedReason,
                                onUnarchive = { projectActions.toggleEpicArchived(epic) },
                                onEditDescription = { mgmt.describingEpicId = epic.id },
                            )
                        }

                        tabRowAndFilters()

                        if (state.pageWriteNote != null) {
                            Box(Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp)) {
                                ZkWriteDisabledNote(state.pageWriteNote)
                            }
                        }

                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (issues.isEmpty()) {
                                val filtered = hasFilters(effectiveFilters, includeEpic = !onEpic && !onAll)
                                Column(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        if (filtered) {
                                            ZkEmptyState(
                                                icon = ZkIcons.Funnel,
                                                title = "No matching issues",
                                                message = "Try adjusting or clearing your filters.",
                                                actionLabel = "Clear filters",
                                                onAction = { uiState.clearFilters(filterScope) },
                                            )
                                        } else {
                                            ZkEmptyState(
                                                icon = ZkIcons.ListTodo,
                                                title = "No issues here",
                                                message = "Issues in this project will show up here.",
                                            )
                                        }
                                    }
                                    PillClearance()
                                }
                            }
                        }
                    }
                }
            }
        }

        if (layout == ProjectLayout.Daily) {
            DailyActionOverlays(
                controller = dailyActions,
                view = view,
                today = today,
                writeRefusedReason = state.writeRefusedReason,
            )
        }

        // Filter picker overlay
        FilterPickerOverlay(
            visible = filterOpen,
            projectId = if (onAll) null else projectId,
            includeEpic = !onEpic && !onAll,
            view = view,
            selected = effectiveFilters,
            onToggle = { kind, value -> uiState.toggleFilter(filterScope, kind, value) },
            onDismiss = { filterOpen = false },
        )

        if (projectActions != null) {
            ProjectManagementOverlays(
                state = mgmt,
                replica = view,
                credentials = replica.activeSession()?.credentials,
                writeRefusedReason = state.writeRefusedReason,
                actions = projectActions,
                onProjectDeleted = { onProjectDeleted() },
                onEpicCreated = { created -> onSelectEpic(created.id) },
                onEpicDeleted = { if (onEpic) onSelectEpic(null) },
            )
        }
    }
}

@Composable
private fun RowScope.ProjectCompactTitle(
    onAll: Boolean,
    project: com.uesteibar.zirkular.replica.Project?,
    epic: com.uesteibar.zirkular.replica.Epic?,
) {
    val c = Zk.colors
    when {
        onAll -> {
            ZkIcon(ZkIcons.Kanban, tint = c.t1, size = 18.dp)
            ZkText("All projects", style = Zk.type.heading, color = c.t1, maxLines = 1)
        }
        epic != null && project != null -> {
            ZkProjectIcon(project = project, size = 18.dp, tint = c.t1)
            val title = if (epic.archived) "${epic.name} (archived)" else epic.name
            ZkText(title, style = Zk.type.heading, color = c.t1, maxLines = 1)
        }
        project != null -> {
            ZkProjectIcon(project = project, size = 18.dp, tint = c.t1)
            ZkText(project.name, style = Zk.type.heading, color = c.t1, maxLines = 1)
        }
    }
}

@Composable
private fun ProjectHeader(
    onAll: Boolean,
    project: com.uesteibar.zirkular.replica.Project?,
    epic: com.uesteibar.zirkular.replica.Epic?,
    epicIssues: List<com.uesteibar.zirkular.replica.Issue>,
    onBackToProject: () -> Unit,
) {
    val c = Zk.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ZkDimens.page)
            .padding(top = 2.dp, bottom = 10.dp),
    ) {
        when {
            onAll -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ZkIcon(ZkIcons.Kanban, tint = c.t1, size = 24.dp)
                    ZkText(
                        text = "All projects",
                        modifier = Modifier.semantics { heading() },
                        style = Zk.type.title,
                        color = c.t1,
                    )
                }
            }
            epic != null && project != null -> {
                val prog = remember(epicIssues) { epicProgress(epicIssues) }
                Row(
                    Modifier
                        .clickable(role = Role.Button, onClick = onBackToProject)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ZkProjectIcon(project = project, size = 14.dp, tint = c.t3)
                    ZkText(project.name, style = Zk.type.secondary, color = c.t3)
                    if (prog.total > 0) {
                        ZkText("· ${prog.done}/${prog.total}", style = Zk.type.secondary, color = c.t4)
                    }
                }
                Spacer(Modifier.height(2.dp))
                val title = if (epic.archived) "${epic.name} (archived)" else epic.name
                ZkText(
                    text = title,
                    modifier = Modifier.semantics { heading() },
                    style = Zk.type.title,
                    color = c.t1,
                    maxLines = 2,
                )
            }
            project != null -> {
                ZkText(project.key, style = Zk.type.mono, color = c.t3)
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ZkProjectIcon(project = project, size = 24.dp, tint = c.t1)
                    ZkText(
                        text = project.name,
                        modifier = Modifier.semantics { heading() },
                        style = Zk.type.title,
                        color = c.t1,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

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

