package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.ui.components.SavedWhileOpen
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import com.uesteibar.zirkular.ui.newissue.NEW_ISSUE_ORIGIN_SAVER
import com.uesteibar.zirkular.ui.drafts.notSent
import com.uesteibar.zirkular.ui.drafts.rememberAnswerDrafts
import com.uesteibar.zirkular.ui.drafts.ANSWER_STILL_HERE
import com.uesteibar.zirkular.ui.drafts.ANSWER_KEPT
import com.uesteibar.zirkular.replica.replicaKey
import com.uesteibar.zirkular.replica.WriteResult
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.compose.ui.platform.LocalView
import com.uesteibar.zirkular.ui.recurring.recurrenceToast
import com.uesteibar.zirkular.ui.newissue.DISCARDED_DRAFT
import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.uesteibar.zirkular.ui.search.SearchCommandId
import com.uesteibar.zirkular.ui.search.SearchCommand
import com.uesteibar.zirkular.ui.members.ProfileSection
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.connect.ServerUrl
import com.uesteibar.zirkular.debug.SyncDebugScreen
import com.uesteibar.zirkular.gallery.ComponentsGallery
import com.uesteibar.zirkular.pulse.PulseStore
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.text.TextDrafts
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.session.latestViewKey
import com.uesteibar.zirkular.session.elsewhere
import com.uesteibar.zirkular.ui.move.rememberKeyMoves
import com.uesteibar.zirkular.ui.move.ProjectMoveState
import com.uesteibar.zirkular.ui.move.ProjectMoveHost
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.projects.NewProjectSheet
import com.uesteibar.zirkular.ui.projects.ProjectActions
import com.uesteibar.zirkular.ui.components.ZkMenuDivider
import com.uesteibar.zirkular.ui.push.PushCard
import com.uesteibar.zirkular.ui.components.ZkMenuHeader
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkNavBar
import com.uesteibar.zirkular.ui.components.ZkOfflineBanner
import com.uesteibar.zirkular.ui.components.ZkPillTab
import com.uesteibar.zirkular.ui.components.ZkToastHost

import com.uesteibar.zirkular.ui.inbox.ApiMentionsBackend
import com.uesteibar.zirkular.ui.inbox.DemoTicketCache
import com.uesteibar.zirkular.ui.inbox.InboxScreen
import com.uesteibar.zirkular.ui.inbox.InboxUiState
import com.uesteibar.zirkular.ui.inbox.MarkOutcome
import com.uesteibar.zirkular.ui.inbox.MentionsStore
import com.uesteibar.zirkular.ui.inbox.MentionsToasts
import com.uesteibar.zirkular.ui.inbox.RequestScreen
import com.uesteibar.zirkular.ui.inbox.ScopePage
import com.uesteibar.zirkular.ui.inbox.archiveMark
import com.uesteibar.zirkular.ui.inbox.forYou
import com.uesteibar.zirkular.ui.inbox.pendingRequestCount
import com.uesteibar.zirkular.ui.inbox.previousMark
import com.uesteibar.zirkular.ui.inbox.unreadMark
import com.uesteibar.zirkular.ui.ctxmenu.IssueContextMenuHost
import com.uesteibar.zirkular.ui.ctxmenu.rememberIssueContextMenuState
import com.uesteibar.zirkular.ui.lists.MY_SCOPE
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.ALL_SCOPE
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.lists.MyIssuesScreen
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import com.uesteibar.zirkular.ui.newissue.NewIssueOrigin
import com.uesteibar.zirkular.ui.newissue.NewIssueSheet
import com.uesteibar.zirkular.ui.lists.ProjectScreen
import com.uesteibar.zirkular.ui.members.ConnectAgentSheet
import com.uesteibar.zirkular.ui.members.ConnectNext
import com.uesteibar.zirkular.ui.pickers.ConnectAgentBox
import com.uesteibar.zirkular.ui.members.InviteHumanSheet
import com.uesteibar.zirkular.ui.members.MemberScreen
import com.uesteibar.zirkular.ui.members.MembersScreen
import com.uesteibar.zirkular.ui.members.ProjectAgentsRoute
import com.uesteibar.zirkular.ui.projects.ArchivedEpicsScreen
import com.uesteibar.zirkular.ui.projects.ProjectsScreen
import com.uesteibar.zirkular.ui.pulse.PulseScreen
import com.uesteibar.zirkular.ui.search.RecentItemsStore
import com.uesteibar.zirkular.ui.search.SearchContext
import com.uesteibar.zirkular.ui.search.SearchScreen
import com.uesteibar.zirkular.ui.issue.issueRoute
import com.uesteibar.zirkular.ui.issue.ISSUE_ROUTE_PATTERN
import com.uesteibar.zirkular.ui.issue.IssueNavTargets
import com.uesteibar.zirkular.ui.issue.IssueScreen
import com.uesteibar.zirkular.ui.projects.TransferSheet
import com.uesteibar.zirkular.ui.projects.transferTargets
import com.uesteibar.zirkular.ui.recurring.OPEN_LABEL
import com.uesteibar.zirkular.ui.recurring.RecurrenceReads
import com.uesteibar.zirkular.ui.recurring.recurringCreatedMessage
import com.uesteibar.zirkular.ui.recurring.RECURRING_LIST_ROUTE
import com.uesteibar.zirkular.ui.recurring.RECURRING_ROUTE
import com.uesteibar.zirkular.ui.recurring.RecurringListScreen
import com.uesteibar.zirkular.ui.recurring.RecurringScreen
import com.uesteibar.zirkular.ui.recurring.recurringListRoute
import com.uesteibar.zirkular.ui.recurring.recurringRoute
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.workspaces.RemoveMemberSheet
import com.uesteibar.zirkular.ui.workspaces.WORKSPACE_SETTINGS_ROUTE
import com.uesteibar.zirkular.ui.workspaces.WorkspaceActions
import com.uesteibar.zirkular.ui.workspaces.WorkspaceFormSheet
import com.uesteibar.zirkular.ui.workspaces.WorkspaceMenu
import com.uesteibar.zirkular.ui.workspaces.WorkspaceSettingsScreen
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

private val ISSUE_TOAST_CLEARANCE = 84.dp
private const val MEMBER_ROUTE = "member/{id}"
private const val BACK_TO_REQUEST = "Back to request"

/** The signed-in app: pages under the floating pill, the search button and the pill's menu. */
@Composable
fun Shell(
    session: StoredSession,
    carry: ShellCarry,
    waiting: StateFlow<List<WorkspaceWaiting>>,
    onOpenWorkspace: (slug: String) -> Unit,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    drafts: TextDrafts,
    workspaceActions: WorkspaceActions,
    api: ZirkularApi,
    pulse: PulseStore,
    onRefreshSession: () -> Unit,
    onSignOut: () -> Unit,
    savedViews: StateFlow<Map<String, LatestView>> = remember { MutableStateFlow(emptyMap()) },
    onPersistView: (ReplicaKey, LatestView) -> Unit = { _, _ -> },
    savedScopes: StateFlow<Map<ScopePage, Set<String>>> = remember { MutableStateFlow(emptyMap()) },
    onPersistScope: (ScopePage, Set<String>) -> Unit = { _, _ -> },
    savedLayouts: StateFlow<Map<String, ProjectLayout>> = remember { MutableStateFlow(emptyMap()) },
    onPersistLayout: (String, ProjectLayout) -> Unit = { _, _ -> },
    savedShowSubIssues: StateFlow<Boolean> = remember { MutableStateFlow(true) },
    onPersistShowSubIssues: (Boolean) -> Unit = {},
    /** The marks of Get started; null until read from the phone. */
    savedGetStarted: StateFlow<Map<String, GetStartedMark>?> = remember { MutableStateFlow(null) },
    onPersistGetStarted: (ReplicaKey, GetStartedMark) -> Unit = { _, _ -> },
    openLink: AppLink? = null,
    onLinkOpened: () -> Unit = {},
    notices: Flow<String> = emptyFlow(),
) {
    val nav = rememberNavController()
    val uri = LocalUriHandler.current
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val place = Place.under(route) ?: Place.start
    val inSettings = route == WORKSPACE_SETTINGS_ROUTE
    val onIssue = route == ISSUE_ROUTE_PATTERN
    val onSearch = route == Place.Search.route
    val onRequest = route == "request/{id}"
    val hideNavBar = onIssue || onSearch || onRequest
    // The Pulse page says itself from when it is.
    val saysOffline = route != Place.Pulse.route
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var connectAgentOpen by rememberSaveable { mutableStateOf(false) }
    var inviteHumanOpen by rememberSaveable { mutableStateOf(false) }
    var signOutConfirmOpen by rememberSaveable { mutableStateOf(false) }
    var newIssue by rememberSaveable(stateSaver = NEW_ISSUE_ORIGIN_SAVER) { mutableStateOf<NewIssueOrigin?>(null) }
    var newWorkspaceOpen by rememberSaveable { mutableStateOf(false) }
    var transferring by remember { mutableStateOf<Project?>(null) }
    var removing by remember { mutableStateOf<Member?>(null) }
    val toastState = carry.toasts
    val recurrenceReads = remember(api, session.credentials) { RecurrenceReads(api, session.credentials) }
    val ctxMenuState = rememberIssueContextMenuState()
    val projectMove = rememberSaveable(saver = ProjectMoveState.Saver) { ProjectMoveState() }
    val keyMoves = rememberKeyMoves()
    val persistedLayouts by savedLayouts.collectAsStateWithLifecycle()
    val persistedShowSubIssues by savedShowSubIssues.collectAsStateWithLifecycle()
    val listsUi = remember {
        ListsUiState(
            initialLayouts = persistedLayouts,
            onPersistLayout = onPersistLayout,
            initialShowSubIssues = persistedShowSubIssues,
            onPersistShowSubIssues = onPersistShowSubIssues,
        )
    }
    LaunchedEffect(persistedLayouts) { listsUi.hydrateLayouts(persistedLayouts) }
    LaunchedEffect(persistedShowSubIssues) { listsUi.hydrateShowSubIssues(persistedShowSubIssues) }
    val recentItems = remember { RecentItemsStore() }
    var searchContext by remember { mutableStateOf(SearchContext()) }
    // The section Search asked a settings page to show, until that page has shown it.
    var profileSection by remember { mutableStateOf<ProfileSection?>(null) }
    var showWorkspaceMembers by remember { mutableStateOf(false) }
    val answerDrafts = rememberAnswerDrafts(session.replicaKey, carry.drafts)
    val inboxUi = remember { InboxUiState(onPersistScope, answerDrafts).apply { segment = carry.segment } }
    // An answer given or withdrawn, on this phone or elsewhere, does not come back as a draft.
    LaunchedEffect(inboxUi) { replica.state.collect(inboxUi.drafts::settle) }
    // The page of the Inbox comes back after the process died, so that its project list reopens over the one it was on.
    rememberSaveable(saver = Saver(save = { inboxUi.segment.name }, restore = { saved ->
        inboxUi.apply { segment = InboxSegment.valueOf(saved) }
    })) { inboxUi }
    LaunchedEffect(inboxUi) { snapshotFlow { inboxUi.segment }.collect { carry.segment = it } }
    val persistedScopes by savedScopes.collectAsStateWithLifecycle()
    LaunchedEffect(persistedScopes) { inboxUi.hydrateScopes(persistedScopes) }
    val ticketCache = remember { DemoTicketCache() }
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val scope = carry.writeScope
    val waitingRows by waiting.collectAsStateWithLifecycle()
    val others = remember(waitingRows, session.workspace) { elsewhere(waitingRows, session.workspace) }
    val openIssueKey = entry?.takeIf { route == ISSUE_ROUTE_PATTERN }
        ?.let { keyMoves.shown(it.id, it.arguments?.getString("key").orEmpty()) }
    LatestViewEffects(
        nav = nav,
        carry = carry,
        inbox = inboxUi,
        entry = entry,
        openIssueKey = openIssueKey,
        replica = replicaState,
        workspaceId = session.workspace?.id.orEmpty(),
        me = session.member.id,
        latest = { savedViews.value[latestViewKey(session.replicaKey)] },
        onRemember = { onPersistView(session.replicaKey, it) },
        linked = openLink != null,
    )
    LaunchedEffect(entry, openIssueKey) {
        when (route) {
            ISSUE_ROUTE_PATTERN -> {
                val key = openIssueKey.orEmpty()
                recentItems.recordIssue(key)
                searchContext = SearchContext(openIssueKey = key)
            }
            "project/{id}", "project/{id}/epic/{epicId}" -> {
                val pid = entry?.arguments?.getString("id").orEmpty()
                recentItems.recordProject(pid)
                searchContext = SearchContext(projectId = pid.takeIf { it != ALL_SCOPE })
            }
            MEMBER_ROUTE -> {
                val mid = entry?.arguments?.getString("id").orEmpty()
                recentItems.recordMember(mid)
                searchContext = SearchContext()
            }
            Place.Search.route -> Unit
            else -> searchContext = SearchContext()
        }
    }
    val mentionsStore = remember(api, replica, scope) {
        MentionsStore(ApiMentionsBackend(api), replica, scope)
    }
    // Its Undo writes to whichever workspace is open, so it goes with this shell, though the toasts stay.
    val mentionsToasts = remember(mentionsStore) { MentionsToasts(toastState) }
    DisposableEffect(mentionsToasts) { onDispose { mentionsToasts.close() } }
    DisposableEffect(session.member.id, mentionsStore) {
        mentionsStore.start(session.member.id)
        onDispose { mentionsStore.stop() }
    }
    LaunchedEffect(replicaState.connection) {
        if (replicaState.connection == ConnectionState.Live && !mentionsStore.state.value.loaded) {
            mentionsStore.reload()
        }
    }
    val mentionsState by mentionsStore.state.collectAsStateWithLifecycle()
    val openDecisionCount = remember(replicaState.view.requests, session.member.id) {
        pendingRequestCount(replicaState.view.requests.values.toList(), session.member.id)
    }
    val hasUnreadMentions = mentionsState.unreadCount > 0
    val pillTabs = remember(openDecisionCount, hasUnreadMentions) {
        Place.tabs.map { tab ->
            if (tab == Place.Inbox) {
                ZkPillTab(tab.route, tab.label, tab.icon, badgeCount = openDecisionCount, badgeDot = hasUnreadMentions)
            } else {
                ZkPillTab(tab.route, tab.label, tab.icon)
            }
        }
    }
    LaunchedEffect(route) { ctxMenuState.dismissMenu() }
    // Leaving the workspace ends its "Draft discarded" offer.
    LaunchedEffect(session.replicaKey) {
        if (carry.drafts.discard?.let { it.isOpen && it.owner != session.replicaKey } == true) toastState.dismissKey(DISCARDED_DRAFT)
    }
    fun showToast(message: String, onUndo: (() -> Unit)? = null) {
        if (onUndo != null) toastState.showUndo(message, onUndo = onUndo) else toastState.show(message)
    }
    fun go(to: Place) {
        menuOpen = false
        when (to) {
            Place.ConnectAgent -> connectAgentOpen = true
            Place.InviteHuman -> inviteHumanOpen = true
            Place.Search -> nav.navigate(Place.Search.route) { launchSingleTop = true }
            else -> nav.goTo(to)
        }
    }

    val person = Person(session.member.id, owner = session.workspace?.isOwned == true)
    val marks by savedGetStarted.collectAsStateWithLifecycle()
    val getStarted = rememberGetStarted(replicaState, session.replicaKey, person, marks, onPersistGetStarted)
    val projectActions = remember(writes, toastState, scope) { ProjectActions(writes, toastState, scope) }
    var newProjectOpen by rememberSaveable { mutableStateOf(false) }
    fun openStep(step: Step) {
        menuOpen = false
        when (step) {
            Step.Connect -> connectAgentOpen = true
            Step.Project -> newProjectOpen = true
            Step.Issue -> {
                val view = replicaState.view
                newIssue = NewIssueOrigin(picks = firstIssuePicks(view, myAgents(view, person)))
            }
        }
    }

    val connectNext = ConnectNext(person, session.workspaces.size > 1, writing = newIssue != null) { step, agent ->
        val picks = if (step == Step.Issue) firstIssuePicks(replica.state.value.view, listOf(agent)) else null
        if (picks != null) newIssue = NewIssueOrigin(picks = picks) else openStep(step)
    }

    // A route another slice has not built yet is not in the graph: say so instead of crashing.
    fun open(route: String) {
        runCatching { nav.navigate(route) }.onFailure { toastState.show("That page is not ready yet") }
    }
    val window = LocalView.current
    val gone = remember { booleanArrayOf(false) }
    DisposableEffect(Unit) {
        gone[0] = false
        onDispose { gone[0] = true }
    }
    // An answer the server did not take is still a draft: go back to it, or offer to if the reader is writing.
    fun answerFailed(requestId: String, refused: WriteResult.Refused) {
        val route = "request/${Uri.encode(requestId)}"
        val typing = ViewCompat.getRootWindowInsets(window)?.isVisible(WindowInsetsCompat.Type.ime()) == true ||
            newIssue != null
        val back = { nav.navigate(route) { launchSingleTop = true } }
        when {
            gone[0] -> toastState.show(notSent("your answer", refused, ANSWER_KEPT))
            typing -> toastState.show(
                notSent("your answer", refused, ANSWER_KEPT),
                actionLabel = BACK_TO_REQUEST,
                onAction = back,
                key = "unsent-answer:$requestId",
            )
            else -> {
                back()
                toastState.show(notSent("your answer", refused, ANSWER_STILL_HERE))
            }
        }
    }
    fun open(screen: ShellLink) {
        if (screen == ShellLink.NewIssue) {
            newIssue = NewIssueOrigin()
            return
        }
        val today = LocalDate.now()
        nav.goTo(Place.MyIssues)
        listsUi.selectLayout(MY_SCOPE, ProjectLayout.Daily)
        listsUi.selectDailyDay(MY_SCOPE, today)
        if (screen == ShellLink.NewIssueToday) newIssue = NewIssueOrigin(onMyIssues = true, dueDate = isoDay(today))
    }
    fun openWorkspaceSettings() = nav.navigate(WORKSPACE_SETTINGS_ROUTE) { launchSingleTop = true }
    // A tab comes back with the pages that were opened over it, but Search names one page: show that one.
    fun showPlace(to: Place) {
        nav.goTo(to)
        nav.popBackStack(to.route, inclusive = false)
    }
    fun openFromSearch(command: SearchCommand) {
        nav.popBackStack()
        when (command.id) {
            SearchCommandId.GoInbox -> showPlace(Place.Inbox)
            SearchCommandId.GoPulse -> showPlace(Place.Pulse)
            SearchCommandId.GoMyIssues -> showPlace(Place.MyIssues)
            SearchCommandId.GoDaily -> {
                open(ShellLink.Daily)
                nav.popBackStack(Place.MyIssues.route, inclusive = false)
            }
            SearchCommandId.GoProjects -> showPlace(Place.Projects)
            SearchCommandId.GoAllProjects -> nav.navigate("project/$ALL_SCOPE")
            SearchCommandId.GoMembers -> showPlace(Place.Members)
            SearchCommandId.GoProfile -> showPlace(Place.Profile)
            SearchCommandId.GoNotificationSettings -> {
                profileSection = ProfileSection.Notifications
                showPlace(Place.Profile)
            }
            SearchCommandId.GoDeviceSettings -> {
                profileSection = ProfileSection.Devices
                showPlace(Place.Profile)
            }
            SearchCommandId.GoWorkspaceSettings -> openWorkspaceSettings()
            SearchCommandId.GoMembersAndRoles -> {
                showWorkspaceMembers = true
                openWorkspaceSettings()
            }
            SearchCommandId.GoRecurring -> command.projectId?.let { nav.navigate(recurringListRoute(it)) }
            SearchCommandId.GoArchivedEpics -> command.projectId?.let { nav.navigate("project/$it/archived") }
            // Not pages: Search runs these itself.
            SearchCommandId.CreateIssue, SearchCommandId.CreateProject, SearchCommandId.CreateEpic,
            SearchCommandId.ConnectAgent, SearchCommandId.EditTitle, SearchCommandId.AddSubIssue,
            SearchCommandId.DeleteIssue,
            -> Unit
        }
    }
    val onTransferProject = { id: String -> transferring = replicaState.view.projects[id] }
        .takeIf { transferTargets(session.workspaces, session.workspace).isNotEmpty() }
    LaunchedEffect(openLink) {
        when (val target = (openLink ?: return@LaunchedEffect).target) {
            is LinkTarget.Issue -> open(issueRoute(target.key))
            is LinkTarget.Request -> open("request/${Uri.encode(target.id)}")
            is LinkTarget.Project -> open("project/${Uri.encode(target.id)}")
            is LinkTarget.Screen -> open(target.screen)
            is LinkTarget.NotAMember -> toastState.show("You are not in the workspace ${target.slug}")
            LinkTarget.Workspace -> Unit
        }
        onLinkOpened()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(notices, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            notices.collect { toastState.show(it) }
        }
    }



    ConnectAgentBox(onConnect = { connectAgentOpen = true }, Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Column(Modifier.fillMaxSize()) {
            if (saysOffline) {
                ZkOfflineBanner(
                    connection = replicaState.connection,
                    onRetry = { scope.launch { replica.catchUp() } },
                )
            }
            Box(
                Modifier
                    .weight(1f)
                    .then(
                        if (saysOffline && replicaState.connection == ConnectionState.Offline) {
                            Modifier.consumeWindowInsets(WindowInsets.statusBars)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                NavHost(
                    navController = nav,
                    startDestination = Place.start.route,
                    enterTransition = { fadeIn(tween(160)) },
                    exitTransition = { fadeOut(tween(120)) },
                ) {
                    composable(ISSUE_ROUTE_PATTERN) { back ->
                        val key = keyMoves.shown(back.id, back.arguments?.getString("key").orEmpty())
                        val mentionRow = inboxUi.activeMentionRow?.takeIf { it.issueKey == key }
                        val fy = remember(mentionRow) { mentionRow?.let(::forYou) }
                        val canWrite = replicaState.writeRefusedReason == null
                        val mentionActions = if (mentionRow != null && canWrite) {
                            listOf(
                                ZkAction(ZkIcons.CircleUnread, "Mark as unread") {
                                    val had = mentionsStore.state.value.rows
                                    inboxUi.activeMentionRow = null
                                    nav.popBackStack()
                                    scope.launch {
                                        when (val res = mentionsStore.mark(listOf(unreadMark(mentionRow)))) {
                                            MarkOutcome.Ok -> mentionsToasts.offer("Marked as unread") {
                                                scope.launch {
                                                    val u = mentionsStore.mark(listOf(previousMark(mentionRow)), had = had)
                                                    if (u is MarkOutcome.Failed) showToast(u.message)
                                                }
                                            }
                                            is MarkOutcome.Failed -> showToast(res.message)
                                        }
                                    }
                                },
                                ZkAction(ZkIcons.Archive, "Archive") {
                                    val had = mentionsStore.state.value.rows
                                    inboxUi.activeMentionRow = null
                                    nav.popBackStack()
                                    scope.launch {
                                        when (val res = mentionsStore.mark(listOf(archiveMark(mentionRow)))) {
                                            MarkOutcome.Ok -> mentionsToasts.offer("Archived") {
                                                scope.launch {
                                                    val u = mentionsStore.mark(listOf(previousMark(mentionRow)), had = had)
                                                    if (u is MarkOutcome.Failed) showToast(u.message)
                                                }
                                            }
                                            is MarkOutcome.Failed -> showToast(res.message)
                                        }
                                    }
                                },
                            )
                        } else {
                            emptyList()
                        }
                        IssueScreen(
                            drafts = drafts,
                            key = key,
                            replica = replica,
                            writes = writes,
                            toasts = toastState.asToaster(),
                            writeScope = scope,
                            kept = carry.drafts,
                            nav = IssueNavTargets(
                                member = { open("member/$it") },
                                project = { open("project/$it") },
                                issue = {
                                    inboxUi.activeMentionRow = null
                                    open(issueRoute(it))
                                },
                                request = { open("request/${Uri.encode(it)}") },
                                url = { runCatching { uri.openUri(it) } },
                                link = workspaceActions::open,
                                recurrence = { pid, rid -> open(recurringRoute(pid, rid)) },
                            ),
                            onBack = {
                                inboxUi.activeMentionRow = null
                                nav.popBackStack()
                            },
                            focusCommentId = fy?.newest,
                            forYouComments = fy?.comments.orEmpty(),
                            extraTopActions = mentionActions,
                            timelineNewestFirst = listsUi.timelineNewestFirst,
                            onToggleTimelineOrder = listsUi::toggleTimelineOrder,
                            repeatPreview = recurrenceReads::preview,
                            onMoveToProject = { projectMove.pick(key) },
                        )
                    }
                    Place.entries.filter { it.available }.forEach { p ->
                        composable(p.route) {
                            when (p) {
                                Place.Inbox -> InboxScreen(
                                    meId = session.member.id,
                                    replica = replica,
                                    mentionsStore = mentionsStore,
                                    mentionsToasts = mentionsToasts,
                                    uiState = inboxUi,
                                    writeScope = scope,
                                    onOpenRequest = { reqId -> nav.navigate("request/${Uri.encode(reqId)}") },
                                    onOpenMention = { row ->
                                        inboxUi.activeMentionRow = row
                                        nav.navigate(issueRoute(row.issueKey))
                                    },
                                    onToast = { showToast(it) },
                                )
                                Place.Pulse -> PulseScreen(
                                    session = session,
                                    pulse = pulse,
                                    replica = replica,
                                    onRetryReplica = { scope.launch { replica.catchUp() } },
                                    onOpenIssue = { key -> nav.navigate(issueRoute(key)) },
                                )
                                Place.MyIssues -> MyIssuesScreen(
                                    memberId = session.member.id,
                                    replica = replica,
                                    writes = writes,
                                    toastState = toastState,
                                    writeScope = scope,
                                    uiState = listsUi,
                                    onOpenIssue = { key -> nav.navigate("issue/$key") },
                                    onOpenProject = { id -> nav.navigate("project/$id") },
                                    onNewIssue = { due -> newIssue = NewIssueOrigin(onMyIssues = true, dueDate = due) },
                                    highlightedIssueKey = ctxMenuState.highlightedKey,
                                    onIssueLongPress = { ctxMenuState.open(it) },
                                    occurrences = recurrenceReads::occurrences,
                                    onOpenRecurring = { pid, rid -> nav.navigate(recurringRoute(pid, rid)) },
                                )
                                Place.Projects -> ProjectsScreen(
                                    meId = session.member.id,
                                    replica = replica,
                                    writes = writes,
                                    toastState = toastState,
                                    writeScope = scope,
                                    onOpenAllProjects = { nav.navigate("project/$ALL_SCOPE") },
                                    onOpenProject = { id -> nav.navigate("project/$id") },
                                    onOpenEpic = { pid, eid -> nav.navigate("project/$pid/epic/$eid") },
                                    onOpenProjectAgents = { id -> nav.navigate("project/$id/agents") },
                                    onOpenArchivedEpics = { id -> nav.navigate("project/$id/archived") },
                                    onOpenRecurring = { id -> nav.navigate(recurringListRoute(id)) },
                                    onTransferProject = onTransferProject,
                                )
                                Place.Search -> SearchScreen(
                                    meId = session.member.id,
                                    replica = replica,
                                    writes = writes,
                                    toastState = toastState,
                                    writeScope = scope,
                                    recentStore = recentItems,
                                    context = searchContext,
                                    onClose = { nav.popBackStack() },
                                    onGo = ::openFromSearch,
                                    onOpenIssue = { key -> nav.popBackStack(); nav.navigate("issue/$key") },
                                    onOpenProject = { id -> nav.popBackStack(); nav.navigate("project/$id") },
                                    onOpenEpic = { pid, eid -> nav.popBackStack(); nav.navigate("project/$pid/epic/$eid") },
                                    onOpenMember = { id -> nav.popBackStack(); nav.navigate("member/$id") },
                                    onConnectAgent = { connectAgentOpen = true },
                                    onCreateIssue = {
                                        val project = searchContext.projectId
                                            ?: searchContext.openIssueKey?.let { replicaState.view.issues[it]?.projectId }
                                        nav.popBackStack()
                                        newIssue = NewIssueOrigin(project = project)
                                    },
                                    onIssueDeleted = {
                                        nav.popBackStack()
                                        nav.popBackStack()
                                    },
                                )
                                Place.Members -> MembersScreen(
                                    meId = session.member.id,
                                    replica = replica,
                                    onOpenMember = { id -> nav.navigate("member/$id") },
                                    onInviteHuman = { inviteHumanOpen = true },
                                    onConnectAgent = { connectAgentOpen = true },
                                )
                                Place.Profile -> MemberScreen(
                                    memberId = session.member.id,
                                    meId = session.member.id,
                                    pushed = false,
                                    credentials = session.credentials,
                                    replica = replica,
                                    writes = writes,
                                    api = api,
                                    onBack = { nav.popBackStack() },
                                    onOpenIssue = { key -> nav.navigate("issue/$key") },
                                    onOpenRequest = { id -> nav.navigate("request/$id") },
                                    onProfileUpdated = onRefreshSession,
                                    onSignOut = onSignOut,
                                    onToast = ::showToast,
                                    section = profileSection,
                                    onSectionShown = { profileSection = null },
                                )
                                Place.ConnectAgent -> ConnectAgentSheet(
                                    visible = true,
                                    credentials = session.credentials,
                                    workspace = session.workspace?.name.orEmpty(),
                                    replica = replica,
                                    api = api,
                                    onOpenMember = { id -> nav.navigate("member/$id") },
                                    onToast = { showToast(it) },
                                    onDismiss = { nav.popBackStack() },
                                    next = connectNext,
                                )
                                Place.InviteHuman -> InviteHumanSheet(
                                    visible = true,
                                    credentials = session.credentials,
                                    api = api,
                                    writeRefusedReason = replicaState.writeRefusedReason,
                                    onToast = { showToast(it) },
                                    onDismiss = { nav.popBackStack() },
                                )
                                Place.Components -> ComponentsGallery()
                                Place.SyncDebugPage -> SyncDebugScreen(
                                    replica = replica,
                                    writes = writes,
                                    onOpenRoute = { target -> nav.navigate(target) },
                                )
                                else -> PlaceholderPage(p)
                            }
                        }
                    }
                    composable(
                        route = MEMBER_ROUTE,
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getString("id").orEmpty()
                        MemberScreen(
                            memberId = id,
                            meId = session.member.id,
                            pushed = true,
                            credentials = session.credentials,
                            replica = replica,
                            writes = writes,
                            api = api,
                            onBack = { nav.popBackStack() },
                            onOpenIssue = { key -> nav.navigate("issue/$key") },
                            onOpenRequest = { reqId -> nav.navigate("request/$reqId") },
                            onProfileUpdated = onRefreshSession,
                            onSignOut = onSignOut,
                            onToast = ::showToast,
                            workspace = session.workspace?.name.orEmpty(),
                            onRemove = { m: Member -> removing = m }.takeIf { session.workspace?.isOwned == true },
                        )
                    }
                    composable(WORKSPACE_SETTINGS_ROUTE) {
                        WorkspaceSettingsScreen(
                            workspace = session.workspace ?: return@composable,
                            workspaces = session.workspaces,
                            host = ServerUrl.display(session.server),
                            meId = session.member.id,
                            replica = replica,
                            actions = workspaceActions,
                            writeScope = scope,
                            onRemove = { removing = it },
                            onToast = { showToast(it) },
                            onBack = { nav.popBackStack() },
                            showMembers = showWorkspaceMembers,
                            onMembersShown = { showWorkspaceMembers = false },
                        )
                    }
                    composable(
                        route = "project/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { backStack ->
                        val id = backStack.arguments?.getString("id").orEmpty()
                        ProjectScreen(
                            projectId = id,
                            epicId = null,
                            memberId = session.member.id,
                            replica = replica,
                            writes = writes,
                            uiState = listsUi,
                            onBack = { nav.popBackStack() },
                            onOpenIssue = { key -> nav.navigate("issue/$key") },
                            onSelectEpic = { nextEpic ->
                                if (nextEpic != null) nav.navigate("project/$id/epic/$nextEpic")
                            },
                            onToast = { message, icon -> toastState.show(message, icon = icon) },
                            onNewIssue = { due, status -> newIssue = NewIssueOrigin(project = id, dueDate = due, status = status) },
                            toastState = toastState,
                            writeScope = scope,
                            onOpenProjectAgents = { pid -> nav.navigate("project/$pid/agents") },
                            onOpenArchivedEpics = { pid -> nav.navigate("project/$pid/archived") },
                            onOpenRecurring = { pid -> nav.navigate(recurringListRoute(pid)) },
                            occurrences = recurrenceReads::occurrences,
                            onOpenRecurrence = { pid, rid -> nav.navigate(recurringRoute(pid, rid)) },
                            onTransferProject = onTransferProject,
                            onProjectDeleted = {
                                if (!nav.popBackStack(Place.Projects.route, inclusive = false)) {
                                    nav.goTo(Place.Projects)
                                }
                            },
                            highlightedIssueKey = ctxMenuState.highlightedKey,
                            onIssueLongPress = { ctxMenuState.open(it) },
                        )
                    }
                    composable(
                        route = "project/{id}/epic/{epicId}",
                        arguments = listOf(
                            navArgument("id") { type = NavType.StringType },
                            navArgument("epicId") { type = NavType.StringType },
                        ),
                    ) { backStack ->
                        val id = backStack.arguments?.getString("id").orEmpty()
                        val epicId = backStack.arguments?.getString("epicId").orEmpty()
                        ProjectScreen(
                            projectId = id,
                            epicId = epicId,
                            memberId = session.member.id,
                            replica = replica,
                            writes = writes,
                            uiState = listsUi,
                            onBack = { nav.popBackStack() },
                            onOpenIssue = { key -> nav.navigate("issue/$key") },
                            onSelectEpic = { nextEpic ->
                                if (nextEpic == null) {
                                    if (!nav.popBackStack("project/$id", inclusive = false)) {
                                        nav.navigate("project/$id") { launchSingleTop = true }
                                    }
                                } else {
                                    nav.navigate("project/$id/epic/$nextEpic") {
                                        popUpTo("project/$id") { inclusive = false }
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onToast = { message, icon -> toastState.show(message, icon = icon) },
                            onNewIssue = { due, status -> newIssue = NewIssueOrigin(project = id, epic = epicId, dueDate = due, status = status) },
                            toastState = toastState,
                            writeScope = scope,
                            onOpenProjectAgents = { pid -> nav.navigate("project/$pid/agents") },
                            onOpenArchivedEpics = { pid -> nav.navigate("project/$pid/archived") },
                            onOpenRecurring = { pid -> nav.navigate(recurringListRoute(pid)) },
                            occurrences = recurrenceReads::occurrences,
                            onOpenRecurrence = { pid, rid -> nav.navigate(recurringRoute(pid, rid)) },
                            onTransferProject = onTransferProject,
                            onProjectDeleted = {
                                if (!nav.popBackStack(Place.Projects.route, inclusive = false)) {
                                    nav.goTo(Place.Projects)
                                }
                            },
                            highlightedIssueKey = ctxMenuState.highlightedKey,
                            onIssueLongPress = { ctxMenuState.open(it) },
                            onOpenMember = { mid -> nav.navigate("member/$mid") },
                            onOpenProject = { pid -> nav.navigate("project/$pid") },
                        )
                    }
                    composable(
                        route = "project/{id}/archived",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getString("id").orEmpty()
                        ArchivedEpicsScreen(
                            projectId = id,
                            replica = replica,
                            writes = writes,
                            toastState = toastState,
                            writeScope = scope,
                            onBack = { nav.popBackStack() },
                            onOpenEpic = { pid, eid -> nav.navigate("project/$pid/epic/$eid") },
                            onOpenProject = { pid ->
                                if (!nav.popBackStack("project/$pid", inclusive = false)) {
                                    nav.navigate("project/$pid") { launchSingleTop = true }
                                }
                            },
                        )
                    }
                    composable(
                        route = RECURRING_LIST_ROUTE,
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getString("id").orEmpty()
                        RecurringListScreen(
                            projectId = id,
                            replica = replica,
                            writes = writes,
                            reads = recurrenceReads,
                            toaster = toastState.asToaster(),
                            writeScope = scope,
                            onBack = { nav.popBackStack() },
                            onOpenProject = { pid ->
                                if (!nav.popBackStack("project/$pid", inclusive = false)) {
                                    nav.navigate("project/$pid") { launchSingleTop = true }
                                }
                            },
                            onOpenRecurring = { pid, rid -> nav.navigate(recurringRoute(pid, rid)) },
                            onNewRecurring = { pid -> newIssue = NewIssueOrigin(project = pid, repeatFirst = true) },
                        )
                    }
                    composable(
                        route = RECURRING_ROUTE,
                        arguments = listOf(
                            navArgument("id") { type = NavType.StringType },
                            navArgument("recurrenceId") { type = NavType.StringType },
                        ),
                    ) { backStackEntry ->
                        RecurringScreen(
                            drafts = drafts,
                            projectId = backStackEntry.arguments?.getString("id").orEmpty(),
                            id = backStackEntry.arguments?.getString("recurrenceId").orEmpty(),
                            replica = replica,
                            writes = writes,
                            reads = recurrenceReads,
                            toaster = toastState.asToaster(),
                            writeScope = scope,
                            onBack = { nav.popBackStack() },
                            onOpenIssue = { key -> nav.navigate("issue/$key") },
                        )
                    }
                    composable(
                        route = "project/{id}/agents",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getString("id").orEmpty()
                        ProjectAgentsRoute(
                            projectId = id,
                            meId = session.member.id,
                            replica = replica,
                            writes = writes,
                            toastState = toastState,
                            onDismiss = { nav.popBackStack() },
                            writeScope = scope,
                        )
                    }
                    composable(
                        route = "request/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { back ->
                        val rawId = back.arguments?.getString("id").orEmpty()
                        val reqId = Uri.decode(rawId)
                        RequestScreen(
                            id = reqId,
                            meId = session.member.id,
                            replica = replica,
                            writes = writes,
                            api = api,
                            uiState = inboxUi,
                            ticketCache = ticketCache,
                            writeScope = scope,
                            toasts = toastState,
                            onBack = { nav.popBackStack() },
                            onOpenIssue = { key ->
                                inboxUi.activeMentionRow = null
                                nav.navigate(issueRoute(key))
                            },
                            onOpenMember = { id -> nav.navigate("member/$id") },
                            onOpenProject = { id -> nav.navigate("project/$id") },
                            onOpenUrl = { runCatching { uri.openUri(it) } },
                            onToast = { showToast(it) },
                            onAnswerFailed = ::answerFailed,
                        )
                    }
                }
            }
        }
        IssueContextMenuHost(
            state = ctxMenuState,
            server = session.server,
            me = session.member.id,
            replica = replica,
            writes = writes,
            toasts = toastState.asToaster(),
            writeScope = scope,
            onMoveToProject = { projectMove.pick(it) },
        )
        ProjectMoveHost(
            state = projectMove,
            keys = keyMoves,
            replica = replica,
            writes = writes,
            me = session.member.id,
            toasts = toastState,
            writeScope = scope,
        )
        ZkToastHost(
            toastState,
            Modifier.align(Alignment.BottomCenter).imePadding(),
            bottomPadding = if (hideNavBar) ISSUE_TOAST_CLEARANCE else ZkDimens.pill + ZkDimens.pillLift + 16.dp,
        )
        if (!hideNavBar) ZkNavBar(
            tabs = pillTabs,
            selectedKey = place.route.takeIf { place.slot == Place.Slot.Tab && !inSettings },
            onSelect = { tab -> Place.of(tab.key)?.let(::go) },
            menuOpen = menuOpen,
            onMenuOpenChange = { menuOpen = it },
            onSearch = { go(Place.Search) },
            searchSelected = place == Place.Search,
            menuIcon = if (inSettings) ZkIcons.Settings else place.icon.takeIf { place.slot == Place.Slot.Menu },
            newElsewhere = others.isNotEmpty(),
            getStarted = getStarted != null,
        ) {
            val member = replicaState.view.members[session.member.id] ?: session.member
            ZkMenuHeader(
                title = member.name,
                subtitle = session.workspace?.name,
                leading = { ZkAvatar(member, size = 32.dp) },
            )
            getStarted?.let { steps ->
                GetStartedMenu(
                    steps,
                    onOpen = ::openStep,
                    onHide = {
                        menuOpen = false
                        onPersistGetStarted(session.replicaKey, GetStartedMark.Hidden)
                    },
                )
            }
            WorkspaceMenu(
                workspaces = session.workspaces,
                open = session.workspace,
                others = others,
                inSettings = inSettings,
                onOpen = {
                    menuOpen = false
                    if (it.id != session.workspace?.id) {
                        Place.under(route)?.takeIf(Place::staysOnSwitch)?.let { at -> carry.place = at }
                        onOpenWorkspace(it.slug)
                    }
                },
                onSettings = {
                    menuOpen = false
                    openWorkspaceSettings()
                },
                onCreate = {
                    menuOpen = false
                    newWorkspaceOpen = true
                },
            )
            ZkMenuDivider()
            MenuRow(Place.Members, place, ::go)
            if (showsConnectRow(getStarted)) MenuRow(Place.ConnectAgent, place, ::go)
            MenuRow(Place.InviteHuman, place, ::go)
            MenuRow(Place.Profile, place, ::go)
            ZkMenuRow(ZkIcons.LogOut, "Sign out", onClick = {
                menuOpen = false
                signOutConfirmOpen = true
            })
            if (Place.Components.available) {
                MenuRow(Place.Components, place, ::go)
            }
            if (Place.SyncDebugPage.available) {
                MenuRow(Place.SyncDebugPage, place, ::go)
            }
        }
        WorkspaceFormSheet(
            visible = newWorkspaceOpen,
            editing = null,
            host = ServerUrl.display(session.server),
            writeRefusedReason = replicaState.writeRefusedReason,
            scope = scope,
            onSubmit = workspaceActions::create,
            onDismiss = { newWorkspaceOpen = false },
        )
        TransferSheet(
            project = transferring,
            workspaces = session.workspaces,
            open = session.workspace,
            view = replicaState.view,
            actions = workspaceActions,
            scope = scope,
            onDismiss = { transferring = null },
        )
        RemoveMemberSheet(
            member = removing,
            meId = session.member.id,
            workspace = session.workspace,
            actions = workspaceActions,
            scope = scope,
            onRemoved = {
                removing = null
                if (route == MEMBER_ROUTE) nav.popBackStack()
            },
            onDismiss = { removing = null },
        )
        NewProjectSheet(
            visible = newProjectOpen,
            writeRefusedReason = replicaState.writeRefusedReason,
            actions = projectActions,
            onCreated = { created -> open("project/${Uri.encode(created.id)}") },
            onDismiss = { newProjectOpen = false },
        )
        SavedWhileOpen(newIssue != null) {
            NewIssueSheet(
                origin = newIssue,
                replica = replica,
                writes = writes,
                credentials = session.credentials,
                owner = session.replicaKey,
                me = session.member.id,
                drafts = carry.drafts,
                writeScope = scope,
                onCreated = { key ->
                    newIssue = null
                    showToast("$key created")
                },
                onDismiss = { newIssue = null },
                preview = recurrenceReads::preview,
                toasts = toastState,
                onRecurringCreated = { rec, first ->
                    newIssue = null
                    toastState.show(
                        recurringCreatedMessage(first, LocalDate.now()),
                        actionLabel = OPEN_LABEL,
                        onAction = { open(recurringRoute(rec.projectId, rec.id)) },
                        icon = ZkIcons.Repeat,
                        key = recurrenceToast(rec.id),
                    )
                },
            )
        }
        ConnectAgentSheet(
            visible = connectAgentOpen,
            credentials = session.credentials,
            workspace = session.workspace?.name.orEmpty(),
            replica = replica,
            api = api,
            onOpenMember = { id -> nav.navigate("member/$id") },
            onToast = { showToast(it) },
            onDismiss = { connectAgentOpen = false },
            next = connectNext,
        )
        InviteHumanSheet(
            visible = inviteHumanOpen,
            credentials = session.credentials,
            api = api,
            writeRefusedReason = replicaState.writeRefusedReason,
            onToast = { showToast(it) },
            onDismiss = { inviteHumanOpen = false },
        )
        ZkConfirmSheet(
            visible = signOutConfirmOpen,
            title = "Sign out?",
            message = "This phone forgets its token. To sign in again, scan a pairing code from Zirkular on the web.",
            confirmLabel = "Sign out",
            onConfirm = {
                signOutConfirmOpen = false
                onSignOut()
            },
            onDismiss = { signOutConfirmOpen = false },
        )
        PushCard(onToast = { showToast(it) })
    }
}

@Composable
private fun MenuRow(target: Place, current: Place, go: (Place) -> Unit) =
    ZkMenuRow(target.icon, target.label, onClick = { go(target) }, selected = target == current)

/** Top-level places swap in place: one entry per place, each keeps its state when you come back. */
internal fun NavHostController.goTo(place: Place) = navigate(place.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
