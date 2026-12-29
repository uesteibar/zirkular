package com.uesteibar.zirkular.ui.search

import kotlinx.coroutines.async
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.projects.NewEpicSheet
import com.uesteibar.zirkular.ui.projects.NewProjectSheet
import com.uesteibar.zirkular.ui.projects.ProjectActions
import com.uesteibar.zirkular.ui.projects.TextEditCardSheet
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val DISABLED_ALPHA = 0.4f
private const val TITLE_MAX = 200

/** What a long view name leaves of its row to the project's name. */
private val VIEW_ROW_PROJECT_MIN = 48.dp

/**
 * Search and actions screen (`search`), behind the round search button.
 * Follows Linear Android's search anatomy (`f037.png`): "Search" header with top-right compose
 * action, recently viewed items + grouped actions/results, and a floating stadium search pill
 * beside a round close button lifted above the keyboard.
 */
@Composable
fun SearchScreen(
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    writeScope: CoroutineScope,
    recentStore: RecentItemsStore,
    context: SearchContext,
    /** What waits for the reader, as the Inbox counts it. */
    waiting: Waiting,
    onClose: () -> Unit,
    /** Opens the Inbox on the segment of a "Waiting for you" row. */
    onOpenInbox: (InboxSegment) -> Unit,
    /** Opens the page of a command in the Go to group. */
    onGo: (SearchCommand) -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenView: (projectId: String, viewId: String) -> Unit,
    onOpenEpic: (projectId: String, epicId: String) -> Unit,
    onOpenMember: (String) -> Unit,
    onConnectAgent: () -> Unit,
    onCreateIssue: () -> Unit,
    onIssueDeleted: () -> Unit = {},
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val view = state.view
    val writeRefused = state.writeRefusedReason
    val pageNote = state.pageWriteNote
    val canWrite = writeRefused == null
    val projectActions = remember(writes, toastState, writeScope) { ProjectActions(writes, toastState, writeScope) }

    var query by rememberSaveable { mutableStateOf("") }
    var newProjectOpen by rememberSaveable { mutableStateOf(false) }
    var newEpicProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingTitleKey by rememberSaveable { mutableStateOf<String?>(null) }
    var addingSubIssueKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDeleteKey by rememberSaveable { mutableStateOf<String?>(null) }

    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() }.getOrNull() }

    val output = remember(view, meId, query, context, waiting) {
        searchResults(view, meId, query, context, waiting)
    }
    val recentResolved = remember(view, recentStore.refs) {
        recentStore.resolve(view)
    }
    val effectiveProjectId = context.projectId?.takeIf { it in view.projects }
        ?: context.openIssueKey?.let { view.issues[it]?.projectId }?.takeIf { it in view.projects }

    fun runCommand(cmd: SearchCommand) {
        if (cmd.requiresWrite && !canWrite) return
        if (cmd.group == SearchCommandGroup.GoTo) {
            onGo(cmd)
            return
        }
        when (cmd.id) {
            SearchCommandId.CreateIssue -> onCreateIssue()
            SearchCommandId.CreateProject -> newProjectOpen = true
            SearchCommandId.CreateEpic -> effectiveProjectId?.let { newEpicProjectId = it }
            SearchCommandId.ConnectAgent -> {
                onClose()
                onConnectAgent()
            }
            SearchCommandId.EditTitle -> context.openIssueKey?.let { editingTitleKey = it }
            SearchCommandId.AddSubIssue -> context.openIssueKey?.let { addingSubIssueKey = it }
            SearchCommandId.DeleteIssue -> context.openIssueKey?.let { confirmingDeleteKey = it }
            // The Go to group, handled above.
            else -> Unit
        }
    }

    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            ZkTopBar(
                title = "Search",
                actions = listOf(
                    ZkAction(ZkIcons.SquarePen, "Create issue", onClick = onCreateIssue),
                ),
            )

            if (pageNote != null) {
                ZkWriteDisabledNote(
                    reason = pageNote,
                    modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 4.dp),
                )
            }

            if (query.isNotBlank() && output.isEmpty) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(
                        icon = ZkIcons.Search,
                        title = "No matches",
                        message = "No issues, projects, views, members, or actions match “${query.trim()}”.",
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
                ) {
                    if (query.isBlank()) {
                        waitingSection(output.waiting, onOpenInbox)
                        recentSection(
                            recent = recentResolved,
                            fallbackIssues = output.issues,
                            replica = view,
                            onOpenIssue = onOpenIssue,
                            onOpenProject = onOpenProject,
                            onOpenMember = onOpenMember,
                        )
                        commandSection("This issue", output.issueActions, canWrite, ::runCommand)
                        commandSection("Go to", output.goTo, canWrite, ::runCommand)
                        commandSection("Create", output.create, canWrite, ::runCommand)
                    } else {
                        waitingSection(output.waiting, onOpenInbox)
                        projectsSection(output.projects, onOpenProject)
                        viewsSection(output.views, onOpenView)
                        issuesSection(output.issues, view, onOpenIssue)
                        membersSection(output.members, onOpenMember)
                        commandSection("Go to", output.goTo, canWrite, ::runCommand)
                        commandSection("Create", output.create, canWrite, ::runCommand)
                        commandSection("This issue", output.issueActions, canWrite, ::runCommand)
                    }
                }
            }

            FloatingSearchBar(
                query = query,
                onQueryChange = { query = it },
                onClose = onClose,
                focusRequester = searchFocus,
                modifier = Modifier.padding(bottom = bottomBarPadding()),
            )
        }

        NewProjectSheet(
            visible = newProjectOpen,
            writeRefusedReason = writeRefused,
            actions = projectActions,
            onCreated = { created -> onOpenProject(created.id) },
            onDismiss = { newProjectOpen = false },
        )

        NewEpicSheet(
            visible = newEpicProjectId != null,
            project = newEpicProjectId?.let { view.projects[it] },
            replica = view,
            credentials = replica.activeSession()?.credentials,
            writeRefusedReason = writeRefused,
            actions = projectActions,
            onCreated = { created -> onOpenEpic(created.projectId, created.id) },
            onDismiss = { newEpicProjectId = null },
        )

        val editIssue = editingTitleKey?.let { view.issues[it] }
        TextEditCardSheet(
            visible = editIssue != null,
            title = "Edit title",
            fieldLabel = "Title",
            initialValue = editIssue?.title.orEmpty(),
            placeholder = "Issue title",
            maxLength = TITLE_MAX,
            writeRefusedReason = writeRefused,
            onSave = { next ->
                val target = editIssue ?: return@TextEditCardSheet
                val trimmed = next.trim()
                if (trimmed.isNotEmpty() && trimmed != target.title) {
                    writeScope.launch {
                        val res = writes.updateIssue(target.key, IssuePatch(title = trimmed))
                        if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
                        else toastState.show("${target.key} updated", icon = ZkIcons.Check)
                    }
                }
            },
            onDismiss = { editingTitleKey = null },
        )

        val subParent = addingSubIssueKey?.let { view.issues[it] }
        TextEditCardSheet(
            visible = subParent != null,
            title = "Add sub-issue",
            fieldLabel = "Title",
            initialValue = "",
            placeholder = "Sub-issue title",
            maxLength = TITLE_MAX,
            writeRefusedReason = writeRefused,
            onSave = { title ->
                val parent = subParent ?: return@TextEditCardSheet
                val trimmed = title.trim()
                if (trimmed.isEmpty()) return@TextEditCardSheet
                writeScope.launch {
                    val created = writes.createIssue(
                        NewIssue(
                            projectId = parent.projectId,
                            title = trimmed,
                            epicId = parent.epicId,
                            status = IssueStatus.Todo.wire,
                        ),
                    )
                    when (created) {
                        is WriteResult.Refused -> toastState.show(created.message, icon = ZkIcons.X)
                        is WriteResult.Ok -> {
                            val linked = writes.addLink(created.value.key, LinkKind.PARENT, parent.key)
                            if (linked is WriteResult.Refused) {
                                toastState.show(linked.message, icon = ZkIcons.X)
                            } else {
                                toastState.show("Added ${created.value.key}", icon = ZkIcons.Check)
                            }
                        }
                    }
                }
            },
            onDismiss = { addingSubIssueKey = null },
        )

        val deleteIssue = confirmingDeleteKey?.let { view.issues[it] }
        ZkConfirmSheet(
            visible = deleteIssue != null,
            title = if (deleteIssue != null) "Delete ${deleteIssue.key}?" else "",
            message = "You can undo it for a few seconds.",
            confirmLabel = "Delete",
            onConfirm = {
                val target = deleteIssue ?: return@ZkConfirmSheet
                confirmingDeleteKey = null
                val deleting = writeScope.async {
                    val res = writes.deleteIssue(target.key)
                    if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
                    res !is WriteResult.Refused
                }
                onIssueDeleted()
                val withdraw = toastState.show(
                    message = "${target.key} deleted",
                    actionLabel = "Undo",
                    icon = ZkIcons.Trash2,
                    onAction = {
                        writeScope.launch {
                            val restored = writes.restoreIssue(target.key)
                            if (restored is WriteResult.Refused) toastState.show(restored.message, icon = ZkIcons.X)
                        }
                    },
                )
                writeScope.launch { if (!deleting.await()) withdraw() }
            },
            onDismiss = { confirmingDeleteKey = null },
        )
    }
}

private fun LazyListScope.waitingSection(
    rows: List<WaitingRow>,
    onOpen: (InboxSegment) -> Unit,
) {
    if (rows.isEmpty()) return
    item(key = "hdr-waiting") { ZkSectionHeader("Waiting for you") }
    items(rows, key = { "waiting-${it.segment.name}" }) { row ->
        WaitingRowItem(row, onClick = { onOpen(row.segment) })
    }
}

/** The same as the palette's row: the label in semibold, with the Inbox's dot. Monochrome, no box. */
@Composable
private fun WaitingRowItem(row: WaitingRow, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.row)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Zk.colors.ink))
        }
        ZkText(
            text = row.label,
            modifier = Modifier.weight(1f),
            style = Zk.type.body.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

private fun LazyListScope.recentSection(
    recent: List<ResolvedRecent>,
    fallbackIssues: List<Issue>,
    replica: Replica,
    onOpenIssue: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenMember: (String) -> Unit,
) {
    if (recent.isNotEmpty()) {
        item(key = "hdr-recent") { ZkSectionHeader("Recently viewed") }
        items(recent, key = { it.stableKey }) { entry ->
            when (entry) {
                is ResolvedRecent.IssueEntry -> SearchIssueRow(entry.issue, replica, onClick = { onOpenIssue(entry.issue.key) })
                is ResolvedRecent.ProjectEntry -> SearchProjectRow(entry.project, onClick = { onOpenProject(entry.project.id) })
                is ResolvedRecent.MemberEntry -> SearchMemberRow(entry.member, onClick = { onOpenMember(entry.member.id) })
            }
        }
    } else if (fallbackIssues.isNotEmpty()) {
        item(key = "hdr-recent") { ZkSectionHeader("Recently viewed") }
        items(fallbackIssues, key = { "recent-fallback-${it.key}" }) { issue ->
            SearchIssueRow(issue, replica, onClick = { onOpenIssue(issue.key) })
        }
    }
}

private fun LazyListScope.issuesSection(
    issues: List<Issue>,
    replica: Replica,
    onOpenIssue: (String) -> Unit,
) {
    if (issues.isEmpty()) return
    item(key = "hdr-issues") { ZkSectionHeader("Issues", count = issues.size) }
    items(issues, key = { "issue-${it.key}" }) { issue ->
        SearchIssueRow(issue, replica, onClick = { onOpenIssue(issue.key) })
    }
}

private fun LazyListScope.projectsSection(
    projects: List<Project>,
    onOpenProject: (String) -> Unit,
) {
    if (projects.isEmpty()) return
    item(key = "hdr-projects") { ZkSectionHeader("Projects", count = projects.size) }
    items(projects, key = { "project-${it.id}" }) { project ->
        SearchProjectRow(project, onClick = { onOpenProject(project.id) })
    }
}

private fun LazyListScope.viewsSection(
    rows: List<ViewRow>,
    onOpenView: (projectId: String, viewId: String) -> Unit,
) {
    if (rows.isEmpty()) return
    item(key = "hdr-views") { ZkSectionHeader("Views", count = rows.size) }
    items(rows, key = { "view-${it.view.id}" }) { row ->
        SearchViewRow(row, onClick = { onOpenView(row.project.id, row.view.id) })
    }
}

/** "Project › View" on one line. The project's name is cut first: the view's takes its width before it. */
@Composable
private fun SearchViewRow(row: ViewRow, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            ZkProjectIcon(project = row.project, size = 18.dp, tint = c.t2)
        }
        ZkText(row.project.name, Modifier.weight(1f, fill = false), color = c.t3)
        ZkText(" › ", color = c.t3)
        ZkText(row.view.name, Modifier.leaving(VIEW_ROW_PROJECT_MIN))
    }
}

/** Measures at most the width on offer less [room], which stays for what comes before. */
private fun Modifier.leaving(room: Dp): Modifier = layout { measurable, constraints ->
    val max = (constraints.maxWidth - room.roundToPx()).coerceAtLeast(constraints.minWidth)
    val placeable = measurable.measure(constraints.copy(maxWidth = max))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

private fun LazyListScope.membersSection(
    members: List<Member>,
    onOpenMember: (String) -> Unit,
) {
    if (members.isEmpty()) return
    item(key = "hdr-members") { ZkSectionHeader("Members", count = members.size) }
    items(members, key = { "member-${it.id}" }) { member ->
        SearchMemberRow(member, onClick = { onOpenMember(member.id) })
    }
}

private fun LazyListScope.commandSection(
    title: String,
    commands: List<SearchCommand>,
    canWrite: Boolean,
    onRun: (SearchCommand) -> Unit,
) {
    if (commands.isEmpty()) return
    item(key = "hdr-cmd-$title") { ZkSectionHeader(title) }
    items(commands, key = { "cmd-${it.id.name}" }) { cmd ->
        val enabled = canWrite || !cmd.requiresWrite
        val c = Zk.colors
        Row(
            Modifier
                .fillMaxWidth()
                .height(ZkDimens.row)
                .then(if (enabled) Modifier else Modifier.alpha(DISABLED_ALPHA))
                .clickable(enabled = enabled, role = Role.Button) { onRun(cmd) }
                .padding(horizontal = ZkDimens.page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                ZkIcon(commandIcon(cmd.id), tint = if (cmd.destructive) c.t1 else c.t2, size = 18.dp)
            }
            ZkText(
                text = cmd.label,
                modifier = Modifier.weight(1f),
                style = if (cmd.destructive) Zk.type.body.copy(fontWeight = FontWeight.SemiBold) else Zk.type.body,
            )
        }
    }
}

@Composable
private fun SearchIssueRow(issue: Issue, replica: Replica, onClick: () -> Unit) {
    val assignee = issue.assigneeId?.let { replica.members[it] }
    val project = replica.projects[issue.projectId]
    val subtitle = if (project != null) "${issue.key} · ${project.name}" else issue.key
    ZkRow(
        title = issue.title,
        subtitle = subtitle,
        leading = { StatusGlyph(wireStatus(issue.status), size = 18.dp) },
        trailing = assignee?.let { m ->
            { ZkAvatar(m, size = 22.dp) }
        },
        onClick = onClick,
    )
}

@Composable
private fun SearchProjectRow(project: Project, onClick: () -> Unit) {
    val subtitle = if (isPersonal(project)) "${project.key} · Only you" else project.key
    ZkRow(
        title = project.name,
        subtitle = subtitle,
        leading = { ZkProjectIcon(project = project, size = 18.dp, tint = Zk.colors.t2) },
        onClick = onClick,
    )
}

@Composable
private fun SearchMemberRow(member: Member, onClick: () -> Unit) {
    ZkRow(
        title = member.name,
        leading = { ZkAvatar(member, size = 24.dp) },
        trailing = {
            ZkText(
                text = if (member.isAgent) "Agent" else member.role.orEmpty(),
                style = Zk.type.secondary,
                color = Zk.colors.t3,
            )
        },
        onClick = onClick,
    )
}

@Composable
private fun FloatingSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = ZkDimens.page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .weight(1f)
                .undoPastKeyboard()
                .focusRequester(focusRequester),
            singleLine = true,
            textStyle = Zk.type.body.copy(color = c.t1),
            cursorBrush = SolidColor(c.t1),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {}),
            decorationBox = { inner ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .zkFloating(CircleShape)
                        .padding(start = 18.dp, end = if (query.isNotEmpty()) 8.dp else 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkIcon(ZkIcons.Search, tint = c.t2, size = 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) ZkText("Search workspace", color = c.t3)
                        inner()
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { onQueryChange("") },
                            contentAlignment = Alignment.Center,
                        ) {
                            ZkIcon(ZkIcons.X, tint = c.t3, size = 16.dp, contentDescription = "Clear search")
                        }
                    }
                }
            },
        )
        ZkIconButton(
            icon = ZkIcons.X,
            contentDescription = "Close search",
            onClick = onClose,
            size = 52.dp,
            iconSize = 20.dp,
        )
    }
}

@Composable
private fun bottomBarPadding() = with(LocalDensity.current) {
    if (WindowInsets.ime.getBottom(this) > 0) {
        0.dp
    } else {
        WindowInsets.navigationBars.getBottom(this).toDp() + 6.dp
    }
}

private fun wireStatus(status: String): IssueStatus =
    IssueStatus.entries.firstOrNull { it.wire == status } ?: IssueStatus.Todo

private fun commandIcon(id: SearchCommandId): ImageVector = when (id) {
    SearchCommandId.GoInbox -> ZkIcons.Inbox
    SearchCommandId.GoPulse -> ZkIcons.Activity
    SearchCommandId.GoMyIssues -> ZkIcons.UserRound
    SearchCommandId.GoDaily -> ZkIcons.Calendar
    SearchCommandId.GoProjects -> ZkIcons.Box
    SearchCommandId.GoAllProjects -> ZkIcons.LayoutGrid
    SearchCommandId.GoMembers -> ZkIcons.Users
    SearchCommandId.GoProfile -> ZkIcons.UserRound
    SearchCommandId.GoWorkspaceSettings -> ZkIcons.Settings
    SearchCommandId.GoNotificationSettings -> ZkIcons.Bell
    SearchCommandId.GoDeviceSettings -> ZkIcons.Smartphone
    SearchCommandId.GoMembersAndRoles -> ZkIcons.Users
    SearchCommandId.GoRecurring -> ZkIcons.Repeat
    SearchCommandId.GoEpics -> ZkIcons.Layers
    SearchCommandId.CreateIssue -> ZkIcons.Plus
    SearchCommandId.CreateProject -> ZkIcons.Plus
    SearchCommandId.CreateEpic -> ZkIcons.Layers
    SearchCommandId.ConnectAgent -> ZkIcons.Plug
    SearchCommandId.EditTitle -> ZkIcons.Pencil
    SearchCommandId.AddSubIssue -> ZkIcons.Plus
    SearchCommandId.DeleteIssue -> ZkIcons.Trash2
}
