package com.uesteibar.zirkular.ui.inbox

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.InboxMark
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSegmentedTabs
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CLOCK_TICK_MS = 30_000L
private const val ANSWERED_PAGE_SIZE = 25

/**
 * The Inbox tab (`Place.Inbox`):
 * - Segmented tabs **Decisions | Mentions**, Decisions first, each with its count.
 * - Decisions: requests addressed to me grouped by issue (`groupInbox`), oldest first, unread dots,
 *   answered folding into an Answered section.
 * - Mentions: `GET /api/me/inbox`, Today / Earlier, newest first, unread dots, open issue at comment,
 *   archive and mark unread with Undo, bulk actions in `⋯`.
 */
@Composable
fun InboxScreen(
    meId: String,
    replica: ReplicaStore,
    mentionsStore: MentionsStore,
    uiState: InboxUiState,
    writeScope: CoroutineScope,
    onOpenRequest: (String) -> Unit,
    onOpenMention: (InboxRow) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = Zk.colors
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val mentionsState by mentionsStore.state.collectAsStateWithLifecycle()
    val r = replicaState.view
    val creds = replica.activeCredentials()
    val canWrite = replicaState.writeRefusedReason == null

    val now by produceState(replica.now()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = replica.now()
        }
    }

    val grouped = remember(r.requests, meId) { groupInbox(r.requests.values.toList(), meId) }
    val page = if (uiState.segment == InboxSegment.Decisions) ScopePage.Decisions else ScopePage.Mentions
    val decPicked = knownPicks(uiState.picks(ScopePage.Decisions), r.projects)
    val menPicked = knownPicks(uiState.picks(ScopePage.Mentions), r.projects)
    val entryProject = { entry: InboxEntry -> r.issues[entry.issueKeyOf]?.projectId }
    val rowProject = { row: InboxRow -> r.issues[row.issueKey]?.projectId }
    val pending = narrow(grouped.pending, entryProject, decPicked)
    val answered = narrow(grouped.answered, entryProject, decPicked).shown
    // The numbers count requests, where the list has one row for a group.
    val waiting = remember(r.requests, meId) { pendingRequests(r.requests.values.toList(), meId) }
    val requestProject = { request: AgentRequest -> r.issues[request.issueKey]?.projectId }
    val waitingHere = narrow(waiting, requestProject, decPicked)
    val splitAns = remember(answered, now) { splitAnswered(answered, now) }
    val visibleAnswered = remember(splitAns, uiState.answeredPages) {
        splitAns.recent + splitAns.older.take(ANSWERED_PAGE_SIZE * uiState.answeredPages)
    }
    val hasMoreAnswered = splitAns.older.size > ANSWERED_PAGE_SIZE * uiState.answeredPages

    val mentionRows = mentionsState.rows
    val mentions = narrow(mentionRows, rowProject, menPicked)
    val shownRows = mentions.shown
    val mentionSections = remember(shownRows, now) { splitMentionsByAge(shownRows, now) }

    fun pageScope(of: ScopePage, picked: Set<String>, hidden: Int) = PageScope(
        name = scopeName(picked, r.projects),
        filtered = picked.isNotEmpty(),
        hidden = hidden,
        mayBeFilling = picked.isNotEmpty() && !replicaState.caughtUp,
        onShowAll = { uiState.setPicks(of, cleared(uiState.picks(of), r.projects)) },
    )
    val decScope = pageScope(ScopePage.Decisions, decPicked, waitingHere.hidden)
    val menScope = pageScope(ScopePage.Mentions, menPicked, mentions.hidden)
    val scope = if (page == ScopePage.Decisions) decScope else menScope
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var openings by remember { mutableIntStateOf(0) }
    val picked = if (page == ScopePage.Decisions) decPicked else menPicked
    val offered = if (page == ScopePage.Decisions) {
        offeredProjects(scopeOrder(r, meId), waiting, requestProject)
    } else {
        offeredProjects(scopeOrder(r, meId), mentionRows, rowProject)
    }

    val decCount = waiting.size
    val menCount = mentionsState.unreadCount
    val tabs = listOf(
        if (decCount > 0) "Decisions  $decCount" else "Decisions",
        if (menCount > 0) "Mentions  $menCount" else "Mentions",
    )

    var menuOpen by remember { mutableStateOf(false) }

    fun applyMentionMarks(
        title: String,
        subtitle: String?,
        changed: List<InboxRow>,
        marks: List<InboxMark>,
    ) {
        if (!canWrite || marks.isEmpty()) return
        val had = mentionRows
        writeScope.launch {
            when (val res = mentionsStore.mark(marks)) {
                MarkOutcome.Ok -> {
                    uiState.showReceipt(
                        title = title,
                        subtitle = subtitle,
                        onUndo = {
                            writeScope.launch {
                                val undoRes = mentionsStore.mark(changed.map(::previousMark), had = had)
                                if (undoRes is MarkOutcome.Failed) onToast(undoRes.message)
                            }
                        },
                    )
                }
                is MarkOutcome.Failed -> onToast(res.message)
            }
        }
    }

    fun runBulk(action: BulkAction) {
        menuOpen = false
        val targets = bulkTargets(shownRows, action)
        if (targets.isEmpty()) return
        val n = targets.size
        val left = hiddenNote(untouched(mentionRows, shownRows, action))
        when (action) {
            BulkAction.ReadAll -> applyMentionMarks(
                title = "Marked $n as read$left",
                subtitle = null,
                changed = targets,
                marks = targets.map(::readMark),
            )
            BulkAction.ArchiveRead -> applyMentionMarks(
                title = "Archived $n read$left",
                subtitle = null,
                changed = targets,
                marks = targets.map(::archiveMark),
            )
            BulkAction.ArchiveAll -> applyMentionMarks(
                title = "Archived $n$left",
                subtitle = null,
                changed = targets,
                marks = targets.map(::archiveMark),
            )
        }
    }

    val decisionsListState = rememberLazyListState()
    val mentionsListState = rememberLazyListState()
    val activeListState = if (uiState.segment == InboxSegment.Decisions) decisionsListState else mentionsListState
    val answeredChevronAngle by animateFloatAsState(if (uiState.answeredOpen) 90f else 0f, label = "ansChev")

    Box(Modifier.fillMaxSize().background(c.bg)) {
        ZkLargeTitleScaffold(
            title = "Inbox",
            actions = listOf(ZkAction(ZkIcons.Ellipsis, "Inbox actions") { menuOpen = true }),
            topBarOverlay = {
                Box(Modifier.align(Alignment.BottomEnd).padding(end = ZkDimens.page)) {
                    ZkPopoverMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                        if (uiState.segment == InboxSegment.Decisions) {
                            ZkPopoverItem(
                                label = if (uiState.answeredOpen) "Hide answered" else "Show answered",
                                icon = ZkIcons.CheckCheck,
                                onClick = {
                                    menuOpen = false
                                    uiState.answeredOpen = !uiState.answeredOpen
                                },
                            )
                        } else {
                            val hasUnread = bulkTargets(shownRows, BulkAction.ReadAll).isNotEmpty()
                            val hasRead = bulkTargets(shownRows, BulkAction.ArchiveRead).isNotEmpty()
                            val hasAny = shownRows.isNotEmpty()
                            InboxPopoverAction(
                                label = "Mark all as read",
                                icon = ZkIcons.CheckCheck,
                                enabled = canWrite && hasUnread,
                                onClick = { runBulk(BulkAction.ReadAll) },
                            )
                            ZkPopoverDivider()
                            InboxPopoverAction(
                                label = "Archive all read",
                                icon = ZkIcons.Archive,
                                enabled = canWrite && hasRead,
                                onClick = { runBulk(BulkAction.ArchiveRead) },
                            )
                            InboxPopoverAction(
                                label = "Archive all",
                                icon = ZkIcons.Archive,
                                enabled = canWrite && hasAny,
                                onClick = { runBulk(BulkAction.ArchiveAll) },
                            )
                        }
                    }
                }
            },
            pinnedControls = {
                Column(Modifier.fillMaxWidth()) {
                    ScopeSwitcher(
                        name = scope.name,
                        filtered = scope.filtered,
                        tiles = scopePictured(picked, offered),
                        replica = r,
                        open = pickerOpen,
                        onClick = {
                            openings++
                            pickerOpen = true
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    ZkSegmentedTabs(
                        tabs = tabs,
                        selected = if (uiState.segment == InboxSegment.Decisions) 0 else 1,
                        onSelect = { idx ->
                            uiState.segment = if (idx == 0) InboxSegment.Decisions else InboxSegment.Mentions
                        },
                        modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp),
                    )
                    ZkWriteDisabledNote(
                        replicaState.pageWriteNote,
                        Modifier.padding(horizontal = ZkDimens.page, vertical = 4.dp),
                    )
                }
            },
            listState = activeListState,
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            when {
                !replicaState.ready && replicaState.connection == ConnectionState.Offline -> {
                    item(key = "inbox-offline") {
                        Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth()) {
                            ZkReplicaOfflineState(state = replicaState, onRetry = { writeScope.launch { replica.catchUp() } })
                        }
                    }
                }
                !replicaState.ready -> {
                    item(key = "inbox-loading") {
                        Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkSpinner()
                        }
                    }
                }
                uiState.segment == InboxSegment.Decisions -> {
                    decisionsListItems(
                        pending = pending.shown,
                        pendingCount = waitingHere.shown.size,
                        scope = decScope,
                        answeredTotal = answered.size,
                        answeredOpen = uiState.answeredOpen,
                        answeredChevronAngle = answeredChevronAngle,
                        visibleAnswered = visibleAnswered,
                        hasMoreAnswered = hasMoreAnswered,
                        seenRequestIds = uiState.seenRequestIds,
                        replica = r,
                        credentials = creds,
                        now = now,
                        onToggleAnswered = { uiState.answeredOpen = !uiState.answeredOpen },
                        onLoadMoreAnswered = { uiState.answeredPages++ },
                        onOpenEntry = { entry ->
                            when (entry) {
                                is InboxEntry.One -> uiState.markSeen(entry.request.id)
                                is InboxEntry.Group -> uiState.markSeen(entry.requests.map { it.id })
                            }
                            onOpenRequest(entry.id)
                        },
                    )
                }
                else -> {
                    mentionsListItems(
                        loaded = mentionsState.loaded,
                        sections = mentionSections,
                        scope = menScope,
                        replica = r,
                        now = now,
                        canWrite = canWrite,
                        onOpen = { row ->
                            if (row.unread && canWrite) {
                                writeScope.launch { mentionsStore.mark(listOf(readMark(row))) }
                            }
                            onOpenMention(row)
                        },
                        onToggleRead = { row ->
                            val mark = if (row.unread) readMark(row) else unreadMark(row)
                            applyMentionMarks(
                                title = if (row.unread) "Marked as read" else "Marked as unread",
                                subtitle = null,
                                changed = listOf(row),
                                marks = listOf(mark),
                            )
                        },
                        onArchive = { row ->
                            val title = r.issues[row.issueKey]?.title
                            applyMentionMarks(
                                title = "Archived",
                                subtitle = if (title != null) "${row.issueKey} $title" else row.issueKey,
                                changed = listOf(row),
                                marks = listOf(archiveMark(row)),
                            )
                        },
                    )
                }
            }
        }

        ScopePickerCard(
            visible = pickerOpen,
            opening = openings,
            page = page,
            replica = r,
            total = if (page == ScopePage.Decisions) waiting.size else mentionRows.size,
            offered = offered,
            picked = picked,
            onToggle = { uiState.setPicks(page, toggled(uiState.picks(page), it)) },
            onAll = scope.onShowAll,
            onDismiss = { pickerOpen = false },
        )

        // Receipt host sits right above the floating bottom pill
        InboxReceiptHost(
            receipt = uiState.receipt,
            onDismiss = { uiState.dismissReceipt(it) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun InboxPopoverAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.alpha(if (enabled) 1f else 0.4f)) {
        ZkPopoverItem(
            label = label,
            icon = icon,
            onClick = { if (enabled) onClick() },
        )
    }
}

private fun LazyListScope.decisionsListItems(
    pending: List<InboxEntry>,
    pendingCount: Int,
    scope: PageScope,
    answeredTotal: Int,
    answeredOpen: Boolean,
    answeredChevronAngle: Float,
    visibleAnswered: List<InboxEntry>,
    hasMoreAnswered: Boolean,
    seenRequestIds: Set<String>,
    replica: Replica,
    credentials: Credentials?,
    now: Long,
    onToggleAnswered: () -> Unit,
    onLoadMoreAnswered: () -> Unit,
    onOpenEntry: (InboxEntry) -> Unit,
) {
    if (pending.isNotEmpty()) {
        item(key = "header-pending") {
            ZkSectionHeader("Needs you", count = pendingCount)
        }
        items(pending, key = { "p:${it.id}" }) { entry ->
            DecisionEntryRow(
                entry = entry,
                done = false,
                unread = entryUnread(entry, seenRequestIds),
                replica = replica,
                credentials = credentials,
                now = now,
                onClick = { onOpenEntry(entry) },
            )
        }
    } else if (!scope.mayBeFilling) {
        item(key = "empty-decisions") {
            Box(Modifier.fillMaxWidth().padding(vertical = 52.dp), contentAlignment = Alignment.Center) {
                ZkEmptyState(
                    icon = ZkIcons.Inbox,
                    title = if (scope.filtered) "Nothing needs you in ${scope.name}" else "Nothing needs you",
                    message = "Agent requests land here.".takeUnless { scope.filtered },
                )
            }
        }
    }
    if (scope.hidden > 0) {
        item(key = "hidden-note") { HiddenNote(scope) }
    }

    if (answeredTotal > 0) {
        item(key = "divider-answered") {
            ZkDivider(Modifier.padding(top = 10.dp))
        }
        item(key = "header-answered") {
            val c = Zk.colors
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(role = Role.Button, onClick = onToggleAnswered)
                    .padding(horizontal = ZkDimens.page, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ZkIcon(ZkIcons.ChevronRight, Modifier.rotate(answeredChevronAngle), tint = c.t4, size = 16.dp)
                ZkText("Answered", style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = c.t4)
                ZkText("$answeredTotal", style = Zk.type.secondary, color = c.t4)
            }
        }
        if (answeredOpen) {
            items(visibleAnswered, key = { "a:${it.id}" }) { entry ->
                DecisionEntryRow(
                    entry = entry,
                    done = true,
                    unread = false,
                    replica = replica,
                    credentials = credentials,
                    now = now,
                    onClick = { onOpenEntry(entry) },
                )
            }
            if (hasMoreAnswered) {
                item(key = "load-more") {
                    Box(
                        Modifier
                            .padding(horizontal = ZkDimens.page, vertical = 8.dp)
                            .clickable(role = Role.Button, onClick = onLoadMoreAnswered)
                            .padding(vertical = 6.dp),
                    ) {
                        ZkText("Load more", style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = Zk.colors.t3)
                    }
                }
            }
        }
    }

    item(key = "pill-clearance") { PillClearance() }
}

@Composable
private fun DecisionEntryRow(
    entry: InboxEntry,
    done: Boolean,
    unread: Boolean,
    replica: Replica,
    credentials: Credentials?,
    now: Long,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(top = 12.dp, bottom = 12.dp),
    ) {
        if (unread && !done) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 7.dp, top = 12.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(c.ink),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            when (entry) {
                is InboxEntry.One -> {
                    val req = entry.request
                    val asker = replica.members[req.from]
                    val issue = replica.issues[req.issueKey]
                    val kind = remember(req.blocks) { kindOf(req) }
                    val app = remember(req.app) { req.parsedApp() }
                    val ans = req.answer

                    if (asker != null) {
                        ZkAvatar(asker, size = 32.dp)
                    } else {
                        ZkAvatar("?", isAgent = true, size = 32.dp)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // Line 1: asker · optional app · kind · time
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ZkText(
                                asker?.short ?: "Agent",
                                style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                                color = if (unread && !done) c.t1 else c.t2,
                            )
                            if (app != null) {
                                ZkText("·", style = Zk.type.secondary, color = c.t4)
                                AppBadge(app, credentials, showName = true, iconSize = 15.dp)
                            }
                            ZkText("·", style = Zk.type.secondary, color = c.t4)
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                ZkIcon(kind.icon, tint = c.t3, size = 14.dp)
                                ZkText(kind.label, style = Zk.type.secondary, color = c.t3)
                            }
                            ZkText(relTime(ans?.at ?: req.createdAt, now), style = Zk.type.caption, color = c.t4)
                        }

                        // Line 2: title
                        ZkText(
                            req.title,
                            style = Zk.type.body.copy(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = when {
                                    done -> FontWeight.Medium
                                    unread -> FontWeight.SemiBold
                                    else -> FontWeight.Medium
                                },
                            ),
                            color = when {
                                done -> c.t3
                                unread -> c.t1
                                else -> c.t2
                            },
                            maxLines = 2,
                        )

                        // Line 3: answer summary OR issue key + title
                        if (ans != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                ZkIcon(ZkIcons.Check, tint = c.t1, size = 14.dp)
                                ZkText(answerSummary(req), style = Zk.type.secondary, color = c.t2)
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ZkText(req.issueKey, style = Zk.type.mono.copy(fontSize = 12.sp), color = c.t4)
                                if (issue != null) {
                                    ZkText(issue.title, style = Zk.type.secondary, color = c.t3)
                                }
                            }
                        }
                    }
                }

                is InboxEntry.Group -> {
                    val rs = entry.requests
                    val fromIds = remember(rs) { askers(rs) }
                    val firstAsker = fromIds.firstOrNull()?.let { replica.members[it] }
                    val names = remember(fromIds, replica.members) {
                        askerNames(fromIds) { id -> replica.members[id]?.short ?: "Agent" }
                    }
                    val issue = replica.issues[entry.issueKey]
                    val open = remember(rs) { openOf(rs) }
                    val newest = remember(rs, done) {
                        rs.maxOfOrNull { if (done) (it.answer?.at ?: it.createdAt) else it.createdAt } ?: 0L
                    }

                    if (firstAsker != null) {
                        ZkAvatar(firstAsker, size = 32.dp)
                    } else {
                        ZkAvatar("?", isAgent = true, size = 32.dp)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ZkText(
                                names,
                                style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                                color = if (unread && !done) c.t1 else c.t2,
                            )
                            ZkText("·", style = Zk.type.secondary, color = c.t4)
                            ZkText(
                                plural(rs.size, "request"),
                                Modifier.weight(1f),
                                style = Zk.type.secondary,
                                color = c.t3,
                            )
                            ZkText(relTime(newest, now), style = Zk.type.caption, color = c.t4)
                        }

                        ZkText(
                            issue?.title ?: entry.issueKey,
                            style = Zk.type.body.copy(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = if (unread && !done) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = when {
                                done -> c.t3
                                unread -> c.t1
                                else -> c.t2
                            },
                            maxLines = 2,
                        )

                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Pips(rs)
                            ZkText(openLabel(rs), style = Zk.type.secondary, color = c.t3)
                            ZkText(entry.issueKey, style = Zk.type.mono.copy(fontSize = 12.sp), color = c.t4)
                            open.firstOrNull()?.let { firstOpen ->
                                ZkText("· ${firstOpen.title}", Modifier.weight(1f), style = Zk.type.secondary, color = c.t3)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.mentionsListItems(
    loaded: Boolean,
    sections: MentionSections,
    scope: PageScope,
    replica: Replica,
    now: Long,
    canWrite: Boolean,
    onOpen: (InboxRow) -> Unit,
    onToggleRead: (InboxRow) -> Unit,
    onArchive: (InboxRow) -> Unit,
) {
    if (!loaded && sections.today.isEmpty() && sections.earlier.isEmpty()) {
        item(key = "mentions-loading") {
            Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                ZkSpinner()
            }
        }
        return
    }

    if (sections.today.isEmpty() && sections.earlier.isEmpty()) {
        if (!scope.mayBeFilling) {
            item(key = "mentions-empty") {
                Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(
                        icon = ZkIcons.Inbox,
                        title = if (scope.filtered) "No notifications in ${scope.name}" else "You’re all caught up",
                        message = "Mentions and replies to you land here.".takeUnless { scope.filtered },
                    )
                }
            }
        }
        if (scope.hidden > 0) {
            item(key = "hidden-note") { HiddenNote(scope) }
        }
        return
    }

    if (sections.today.isNotEmpty()) {
        item(key = "header-today") { ZkSectionHeader("Today") }
        items(sections.today, key = { "m:${it.issueKey}" }) { row ->
            MentionRow(
                row = row,
                replica = replica,
                now = now,
                canWrite = canWrite,
                onClick = { onOpen(row) },
                onToggleRead = { onToggleRead(row) },
                onArchive = { onArchive(row) },
            )
        }
    }
    if (sections.earlier.isNotEmpty()) {
        item(key = "header-earlier") { ZkSectionHeader("Earlier") }
        items(sections.earlier, key = { "m:${it.issueKey}" }) { row ->
            MentionRow(
                row = row,
                replica = replica,
                now = now,
                canWrite = canWrite,
                onClick = { onOpen(row) },
                onToggleRead = { onToggleRead(row) },
                onArchive = { onArchive(row) },
            )
        }
    }
    if (scope.hidden > 0) {
        item(key = "hidden-note") { HiddenNote(scope) }
    }
    item(key = "pill-clearance") { PillClearance() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MentionRow(
    row: InboxRow,
    replica: Replica,
    now: Long,
    canWrite: Boolean,
    onClick: () -> Unit,
    onToggleRead: () -> Unit,
    onArchive: () -> Unit,
) {
    val c = Zk.colors
    val actor = replica.members[row.latest.actor]
    val issue = replica.issues[row.issueKey]
    val more = moreCount(row)
    val preview = remember(row.text, replica.members, replica.projects) { mentionPlainText(row.text, replica) }
    var rowMenuOpen by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = { if (canWrite) rowMenuOpen = true },
            )
            .padding(top = 12.dp, bottom = 12.dp),
    ) {
        if (row.unread) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 7.dp, top = 12.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(c.ink),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (actor != null) {
                ZkAvatar(actor, size = 32.dp)
            } else {
                ZkAvatar("?", isAgent = false, size = 32.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ZkText(
                        actor?.short ?: "Someone",
                        style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                        color = if (row.unread) c.t1 else c.t2,
                    )
                    ZkText(
                        whatHappened(row.latest.kind),
                        Modifier.weight(1f, fill = false),
                        style = Zk.type.secondary,
                        color = c.t3,
                    )
                    if (more > 0) {
                        ZkText("+$more", style = Zk.type.caption.copy(fontWeight = FontWeight.Medium), color = c.t4)
                    }
                    Spacer(Modifier.weight(1f))
                    ZkText(relTime(row.latest.at, now), style = Zk.type.caption, color = c.t4)
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ZkText(row.issueKey, style = Zk.type.mono.copy(fontSize = 12.sp), color = c.t4)
                    ZkText(
                        issue?.title.orEmpty(),
                        Modifier.weight(1f),
                        style = Zk.type.body.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (row.unread) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (row.unread) c.t1 else c.t2,
                    )
                }

                if (preview.isNotEmpty()) {
                    ZkText(preview, style = Zk.type.secondary, color = c.t3, maxLines = 2)
                }
            }
        }

        Box(Modifier.align(Alignment.TopEnd)) {
            ZkPopoverMenu(expanded = rowMenuOpen, onDismiss = { rowMenuOpen = false }) {
                ZkPopoverItem(
                    label = if (row.unread) "Mark as read" else "Mark as unread",
                    icon = if (row.unread) ZkIcons.CheckCheck else ZkIcons.CircleUnread,
                    onClick = {
                        rowMenuOpen = false
                        onToggleRead()
                    },
                )
                ZkPopoverItem(
                    label = "Archive",
                    icon = ZkIcons.Archive,
                    onClick = {
                        rowMenuOpen = false
                        onArchive()
                    },
                )
            }
        }
    }
}
