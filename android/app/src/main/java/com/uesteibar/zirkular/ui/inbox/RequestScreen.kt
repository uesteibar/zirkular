package com.uesteibar.zirkular.ui.inbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.UNDO_WINDOW_MS
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.settledRequest
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.OnKeyboardClosed
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.files.PictureViewer
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.TableBar
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.codeCopier
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CLOCK_TICK_MS = 30_000L
private const val DIRECT_PICK_HOLD_MS = 160L

// Compose scales this by the system animator duration scale: with animations off the bar goes at once.
private const val ACTION_BAR_FADE_MS = 120

/**
 * Route `request/{id}`: renders either a single agent request or a bundle (`issue:KEY`) when
 * several requests on one issue were open together.
 */
@Composable
fun RequestScreen(
    id: String,
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    api: ZirkularApi,
    uiState: InboxUiState,
    ticketCache: DemoTicketCache,
    writeScope: CoroutineScope,
    toasts: ZkToastState,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenMember: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onToast: (String) -> Unit,
    onAnswerFailed: (requestId: String, refused: WriteResult.Refused) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val now by produceState(replica.now()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = replica.now()
        }
    }
    val linked = remember(id, r.requests, meId, state.caughtUp) { linkedRequest(id, r.requests, meId, state.caughtUp) }
    val entry = (linked as? LinkedRequest.Found)?.entry

    LaunchedEffect(entry) {
        when (entry) {
            is InboxEntry.One -> uiState.markSeen(entry.request.id)
            is InboxEntry.Group -> uiState.markSeen(entry.requests.map { it.id })
            null -> Unit
        }
    }

    val pictures = rememberAnswerPictures(uiState.drafts, replica, state.key, writes, writeScope, onToast)

    when (entry) {
        null -> {
            Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
                ZkTopBar(onBack = onBack)
                // While the request may still be on its way, say nothing about it.
                if (linked == LinkedRequest.Missing) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ZkEmptyState(ZkIcons.Inbox, "Request not found", message = "It may have been removed.")
                    }
                }
            }
        }
        is InboxEntry.One -> {
            SingleRequestPage(
                request = entry.request,
                meId = meId,
                replica = replica,
                writes = writes,
                api = api,
                uiState = uiState,
                ticketCache = ticketCache,
                writeScope = writeScope,
                toasts = toasts,
                now = now,
                onBack = onBack,
                onOpenIssue = onOpenIssue,
                onOpenMember = onOpenMember,
                onOpenProject = onOpenProject,
                onOpenUrl = onOpenUrl,
                onToast = onToast,
                onAnswerFailed = onAnswerFailed,
                pictures = pictures,
            )
        }
        is InboxEntry.Group -> {
            BundleRequestPage(
                group = entry,
                requestedId = id,
                meId = meId,
                replica = replica,
                writes = writes,
                api = api,
                uiState = uiState,
                ticketCache = ticketCache,
                writeScope = writeScope,
                toasts = toasts,
                now = now,
                onBack = onBack,
                onOpenIssue = onOpenIssue,
                onOpenMember = onOpenMember,
                onOpenProject = onOpenProject,
                onOpenUrl = onOpenUrl,
                onToast = onToast,
                onAnswerFailed = onAnswerFailed,
                pictures = pictures,
            )
        }
    }
}

/** How the field of a block of a request takes pictures, or that of its own words when the block is null. */
internal typealias PicturesOf = (request: AgentRequest, block: String?, open: (IssueFile) -> Unit) -> FieldPictures

private data class OpenMedia(val items: List<MediaItem>, val index: Int, val forRequest: AgentRequest)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SingleRequestPage(
    request: AgentRequest,
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    api: ZirkularApi,
    uiState: InboxUiState,
    ticketCache: DemoTicketCache,
    writeScope: CoroutineScope,
    toasts: ZkToastState,
    now: Long,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenMember: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onToast: (String) -> Unit,
    onAnswerFailed: (requestId: String, refused: WriteResult.Refused) -> Unit,
    pictures: PicturesOf,
) {
    val c = Zk.colors
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val session = replica.activeSession()
    val creds = session?.credentials
    val canWrite = state.writeRefusedReason == null && request.to == meId
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val asker = r.members[request.from]
    val askerShort = asker?.short ?: "Agent"
    val issue = r.issues[request.issueKey]
    val kind = remember(request.blocks) { kindOf(request) }
    val app = remember(request.app) { request.parsedApp() }
    val draft = uiState.drafts[request.id] ?: remember(request.id, request.blocks) { initialDraft(request) }

    var menuOpen by remember { mutableStateOf(false) }
    var sending by remember(request.id) { mutableStateOf(false) }
    var justSentOptionId by remember(request.id) { mutableStateOf<String?>(null) }
    var openMedia by remember { mutableStateOf<OpenMedia?>(null) }
    var markdownPic by remember { mutableStateOf<IssueFile?>(null) }

    val mdLinks = remember(onOpenMember, onOpenProject, onOpenIssue, onOpenUrl, onToast, context) {
        MarkdownLinks(
            onMember = onOpenMember,
            onProject = onOpenProject,
            onIssue = onOpenIssue,
            onUrl = onOpenUrl,
            onPicture = { markdownPic = it },
            onCode = codeCopier(context, onToast),
        )
    }

    fun updateDraft(change: (DecisionDraft) -> DecisionDraft) = uiState.drafts.change(request, change)

    fun deliver(activeDraft: DecisionDraft, approved: Boolean? = null, directOption: String? = null) {
        if (!canWrite || sending || uiState.drafts.isUploading(request.id)) return
        val summary = answerLine(request, activeDraft, approved)
        sending = true
        if (directOption != null) justSentOptionId = directOption

        val sentAt = System.currentTimeMillis()
        val deferred = writeScope.async { uiState.drafts.send(writes, request, activeDraft, approved) }

        scope.launch {
            if (directOption != null) delay(DIRECT_PICK_HOLD_MS)
            // Refused already (offline): the page stays.
            if (deferred.isCompleted && deferred.await() is WriteResult.Refused) return@launch
            toasts.showSent(sentMessage(askerShort, summary), sentAt + UNDO_WINDOW_MS, listOf(deferred), writeScope) {
                writeScope.launch {
                    if (deferred.await() is WriteResult.Ok) {
                        val reopened = writes.reopenRequest(request.id)
                        if (reopened is WriteResult.Refused) onToast(reopened.message)
                    }
                }
            }
            onBack()
        }

        writeScope.launch {
            val res = deferred.await()
            if (res is WriteResult.Refused) {
                sending = false
                justSentOptionId = null
                onAnswerFailed(request.id, res)
            }
        }
    }

    fun openMediaKey(key: String, swipe: Boolean) {
        val rawItems = mediaOf(request)
        val items = if (swipe) {
            rawItems.map { m -> if (m is MediaItem.Compare && m.key == key) m.copy(initialSwipe = true) else m }
        } else {
            rawItems
        }
        val idx = items.indexOfFirst { it.key == key }.coerceAtLeast(0)
        if (items.isNotEmpty()) openMedia = OpenMedia(items, idx, request)
    }

    // A decision field being written in owns the space above the keyboard: the action bar steps aside, and
    // comes back when the keyboard closes (which also ends the writing) or the focus leaves.
    var writing by remember(request.id) { mutableStateOf(false) }
    var editing by remember { mutableStateOf<EditorState?>(null) }
    val focusManager = LocalFocusManager.current
    OnKeyboardClosed(request.id) { if (writing) focusManager.clearFocus() }

    // The action bar floats over the page's end, and grows when its summary wraps.
    var barHeight by remember(request.id) { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar with anchored popover menu
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = ZkDimens.page, vertical = 8.dp)
                    .height(ZkDimens.control),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
                Spacer(Modifier.weight(1f))
                Box {
                    ZkIconButton(ZkIcons.Ellipsis, "More", { menuOpen = true })
                    ZkPopoverMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                        ZkPopoverItem("Open ${request.issueKey}", icon = ZkIcons.ArrowUpRight, onClick = {
                            menuOpen = false
                            onOpenIssue(request.issueKey)
                        })
                        ZkPopoverItem("Copy link", icon = ZkIcons.Link, onClick = {
                            menuOpen = false
                            val link = session?.server.orEmpty().trimEnd('/') + "/decisions/" + request.id
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Link", link))
                            onToast("Link copied")
                        })
                    }
                }
            }

            // Scrollable content
            val scroll = rememberScrollState()
            Column(
                Modifier
                    .weight(1f)
                    .onFocusChanged { writing = it.hasFocus }
                    .verticalScroll(scroll)
                    // A tap outside ends a selection or the writing of a note, as on the issue page.
                    .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }
                    .padding(horizontal = ZkDimens.page),
            ) {
                // Overline: agent + relative time
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (asker != null) {
                        ZkAvatar(asker, size = 20.dp)
                    }
                    val verb = if (request.state == AgentRequest.PENDING) "asks" else "asked"
                    val who = askedWho(request, meId) { r.members[it]?.short }
                    ZkText(
                        "$askerShort $verb $who · ${relTimeLong(request.createdAt, now)}",
                        style = Zk.type.secondary,
                        color = c.t3,
                        maxLines = 2,
                    )
                }

                Spacer(Modifier.height(6.dp))
                SelectionContainer {
                    ZkText(
                        request.title,
                        Modifier.semantics { heading() },
                        style = Zk.type.title,
                        color = c.t1,
                        maxLines = 4,
                    )
                }
                Spacer(Modifier.height(12.dp))

                // Property band
                FlowRow(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.wash)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RequestIssueChip(request.issueKey, issue, onClick = { onOpenIssue(request.issueKey) })
                    RequestInfoChip {
                        ZkIcon(kind.icon, tint = c.t3, size = 14.dp)
                        ZkText(kind.label, style = Zk.type.secondary, color = c.t2)
                    }
                    if (app != null) {
                        RequestInfoChip {
                            AppBadge(app, creds, showName = true, iconSize = 15.dp)
                        }
                    }
                }

                ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(18.dp))

                // View blocks
                if (viewBlocks(request).isNotEmpty()) {
                    ViewBlocksColumn(
                        request = request,
                        replica = r,
                        credentials = creds,
                        api = api,
                        ticketCache = ticketCache,
                        links = mdLinks,
                        onOpenMedia = ::openMediaKey,
                    )
                    Spacer(Modifier.height(18.dp))
                }

                // Controls or Answered or Withdrawn
                when {
                    request.state == AgentRequest.PENDING && request.to == meId -> {
                        AnswerControlsColumn(
                            request = request,
                            draft = draft,
                            enabled = canWrite && !sending,
                            agentShort = askerShort,
                            replica = r,
                            credentials = creds,
                            api = api,
                            ticketCache = ticketCache,
                            justSentOptionId = justSentOptionId,
                            onDraftChange = ::updateDraft,
                            onDirectPickChoice = { blockId, optId ->
                                val next = draft.copy(values = draft.values + (blockId to BlockValue.Choice(optId)))
                                deliver(next, directOption = optId)
                            },
                            onOpenOptionMedia = { openMediaKey(it.mediaKey, swipe = false) },
                            onWriting = { editing = it },
                            uploading = uiState.drafts.isUploading(request.id),
                            pictures = { pictures(request, it, mdLinks.onPicture) },
                        )
                    }
                    request.answer != null -> {
                        AnsweredRequestView(
                            request = request,
                            answer = request.answer,
                            settled = settledRequest(state, request.id),
                            replica = r,
                            me = meId,
                            now = now,
                            canWrite = state.writeRefusedReason == null,
                            credentials = creds,
                            links = mdLinks,
                            onReopen = {
                                writeScope.launch {
                                    val res = writes.reopenRequest(request.id)
                                    if (res is WriteResult.Refused) onToast(res.message)
                                }
                            },
                        )
                    }
                    request.state == AgentRequest.WITHDRAWN -> {
                        WithdrawnRequestView(request, now)
                    }
                    else -> {
                        val toName = r.members[request.to]?.short ?: "someone else"
                        ZkText("Waiting on $toName.", style = Zk.type.secondary, color = c.t3)
                    }
                }

                Spacer(Modifier.height(maxOf(110.dp, with(LocalDensity.current) { barHeight.toDp() })))
            }
            TableBar(editing, toasts.asToaster())
        }

        // Floating action bar at bottom when pending for me
        AnimatedVisibility(
            visible = request.state == AgentRequest.PENDING && request.to == meId && !writing,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(ACTION_BAR_FADE_MS)),
            exit = fadeOut(tween(ACTION_BAR_FADE_MS)),
        ) {
            RequestFloatingActionBar(
                request = request,
                draft = draft,
                canWrite = canWrite,
                sending = sending,
                uploading = uiState.drafts.isUploading(request.id),
                onSend = { deliver(draft) },
                onDecide = { yes -> deliver(draft, approved = yes) },
                modifier = Modifier.onSizeChanged { barHeight = it.height },
            )
        }
    }

    openMedia?.let { om ->
        MediaViewerDialog(
            items = om.items,
            initialIndex = om.index,
            credentials = creds,
            api = api,
            ticketCache = ticketCache,
            draft = draft,
            onPickOption = if (request.state == AgentRequest.PENDING && canWrite) {
                { option -> updateDraft { it.picking(option) } }
            } else {
                null
            },
            onClose = { openMedia = null },
        )
    }
    PictureViewer(markdownPic, creds) { markdownPic = null }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BundleRequestPage(
    group: InboxEntry.Group,
    requestedId: String,
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    api: ZirkularApi,
    uiState: InboxUiState,
    ticketCache: DemoTicketCache,
    writeScope: CoroutineScope,
    toasts: ZkToastState,
    now: Long,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenMember: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onToast: (String) -> Unit,
    onAnswerFailed: (requestId: String, refused: WriteResult.Refused) -> Unit,
    pictures: PicturesOf,
) {
    val c = Zk.colors
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val creds = replica.activeSession()?.credentials
    val canWrite = state.writeRefusedReason == null

    val rs = group.requests
    val issue = r.issues[group.issueKey]
    val fromIds = remember(rs) { askers(rs) }
    val firstAsker = fromIds.firstOrNull()?.let { r.members[it] }
    val askerLabel = remember(fromIds, r.members) { askerNames(fromIds) { id -> r.members[id]?.short ?: "Agent" } }
    val newestCreated = remember(rs) { rs.maxOfOrNull { it.createdAt } ?: 0L }
    val app = remember(rs) { sharedApp(rs) }
    val answered = answeredCount(rs)
    // One whose picture is on its way is being answered in other words.
    val picks = recommendedPicks(rs).filterNot { uiState.drafts.isUploading(it.request.id) }

    // Track answers sent during this bundle visit so Undo on the closing toast takes them all back
    val sessionSent = remember(group.id) { mutableStateMapOf<String, Deferred<WriteResult<AgentRequest>>>() }
    // When each was sent: the toast offers Undo only while every one of them can still be taken back.
    val sessionSentAt = remember(group.id) { mutableStateMapOf<String, Long>() }
    var activeId by remember(group.id, requestedId) {
        mutableStateOf(
            if (rs.any { it.id == requestedId }) requestedId else openOf(rs).firstOrNull()?.id,
        )
    }
    var sendingId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<EditorState?>(null) }
    var openMedia by remember { mutableStateOf<OpenMedia?>(null) }
    var markdownPic by remember { mutableStateOf<IssueFile?>(null) }

    val context = LocalContext.current
    val mdLinks = remember(onOpenMember, onOpenProject, onOpenIssue, onOpenUrl, onToast, context) {
        MarkdownLinks(
            onMember = onOpenMember,
            onProject = onOpenProject,
            onIssue = onOpenIssue,
            onUrl = onOpenUrl,
            onPicture = { markdownPic = it },
            onCode = codeCopier(context, onToast),
        )
    }

    fun finishBundleIfDone(justAnsweredIds: List<String>, fromId: String) {
        val simulated = rs.map { req ->
            if (req.id in justAnsweredIds) req.copy(state = AgentRequest.ANSWERED) else req
        }
        val next = nextOpenId(simulated, fromId)
        if (next != null) {
            activeId = next
            return
        }
        activeId = null
        val sentSnapshot = sessionSent.toMap()
        val oldestSent = sentSnapshot.keys.mapNotNull { sessionSentAt[it] }.minOrNull()
        val total = rs.size
        toasts.showSent(
            sentMessage(askerLabel, plural(total, "answer")),
            (oldestSent ?: System.currentTimeMillis()) + UNDO_WINDOW_MS,
            sentSnapshot.values,
            writeScope,
        ) {
            writeScope.launch { writes.takeBackAnswers(sentSnapshot, onToast) }
        }
        onBack()
    }

    fun answerLineRequest(req: AgentRequest, draft: DecisionDraft, approved: Boolean? = null) {
        if (!canWrite || sendingId != null || uiState.drafts.isUploading(req.id)) return
        sendingId = req.id
        val deferred = writeScope.async { uiState.drafts.send(writes, req, draft, approved) }
        sessionSent[req.id] = deferred
        sessionSentAt[req.id] = System.currentTimeMillis()
        sendingId = null
        finishBundleIfDone(listOf(req.id), req.id)

        writeScope.launch {
            val res = deferred.await()
            if (res is WriteResult.Refused) {
                sessionSent.remove(req.id)
                onAnswerFailed(req.id, res)
            }
        }
    }

    fun acceptAllRecommended() {
        if (!canWrite || picks.isEmpty()) return
        val doneIds = mutableListOf<String>()
        val batch = mutableListOf<Pair<String, Deferred<WriteResult<AgentRequest>>>>()
        for (p in picks) {
            val d = writeScope.async { writes.answerRequest(p.request.id, pickAnswer(p), hold = true) }
            sessionSent[p.request.id] = d
            sessionSentAt[p.request.id] = System.currentTimeMillis()
            doneIds += p.request.id
            batch += p.request.id to d
        }
        val fromId = activeId ?: rs.first().id
        val stillHere = rs.any { it.id == activeId && it.id !in doneIds && it.state == AgentRequest.PENDING }
        if (!stillHere) {
            finishBundleIfDone(doneIds, fromId)
        }
        writeScope.launch {
            var failed: Pair<String, WriteResult.Refused>? = null
            batch.forEach { (reqId, d) ->
                val res = d.await()
                if (res is WriteResult.Refused) {
                    sessionSent.remove(reqId)
                    if (failed == null) failed = reqId to res
                }
            }
            failed?.let { (reqId, res) -> onAnswerFailed(reqId, res) }
        }
    }

    fun reopenLine(req: AgentRequest) {
        if (!canWrite) return
        sessionSent.remove(req.id)
        writeScope.launch {
            val res = writes.reopenRequest(req.id)
            if (res is WriteResult.Refused) {
                onToast(res.message)
            } else {
                activeId = req.id
            }
        }
    }

    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        // Top bar: back button + floating pips counter pill
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = ZkDimens.page, vertical = 8.dp)
                .height(ZkDimens.control),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
            Spacer(Modifier.weight(1f))
            Row(
                Modifier
                    .height(ZkDimens.control)
                    .zkFloating(CircleShape)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Pips(rs)
                ZkText(
                    "$answered of ${rs.size}",
                    style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium),
                    color = c.t2,
                )
            }
        }

        val focusManager = LocalFocusManager.current
        val scroll = rememberScrollState()
        // The linked line can sit below the fold: bring it into view once, then leave the scroll to the reader.
        val linkedLine = remember { BringIntoViewRequester() }
        var revealed by rememberSaveable(requestedId) { mutableStateOf(false) }
        LaunchedEffect(requestedId) {
            if (!revealed) {
                withFrameNanos {} // the lines have to be laid out before one can be scrolled to
                linkedLine.bringIntoView()
                revealed = true
            }
        }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(scroll)
                // A tap outside ends a selection or the writing of a note, as on the issue page.
                .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }
                .padding(horizontal = ZkDimens.page),
        ) {
            // Overline
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (firstAsker != null) {
                    ZkAvatar(firstAsker, size = 20.dp)
                }
                val verb = if (fromIds.size > 1) "have" else "has"
                ZkText(
                    "$askerLabel $verb ${plural(rs.size, "request")} · ${relTimeLong(newestCreated, now)}",
                    style = Zk.type.secondary,
                    color = c.t3,
                    maxLines = 2,
                )
            }

            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                ZkText(
                    issue?.title ?: group.issueKey,
                    Modifier.semantics { heading() },
                    style = Zk.type.title,
                    color = c.t1,
                    maxLines = 3,
                )
            }
            Spacer(Modifier.height(12.dp))

            // Property band
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.wash)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RequestIssueChip(group.issueKey, issue, onClick = { onOpenIssue(group.issueKey) })
                if (app != null) {
                    RequestInfoChip { AppBadge(app, creds, showName = true, iconSize = 15.dp) }
                }
            }

            ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(14.dp))

            // Group bar: X of Y answered + Accept N recommended
            // The button goes under the count when both do not fit on one line.
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val openCount = openOf(rs).size
                ZkText(
                    if (openCount > 0) "$answered of ${rs.size} answered" else "All ${rs.size} answered",
                    Modifier.align(Alignment.CenterVertically).padding(end = 10.dp),
                    style = Zk.type.secondary.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = c.t2,
                )
                if (picks.isNotEmpty() && canWrite) {
                    Row(
                        Modifier
                            .align(Alignment.CenterVertically)
                            .heightIn(min = 36.dp)
                            .clip(CircleShape)
                            .background(c.hover)
                            .clickable(role = Role.Button, onClick = ::acceptAllRecommended)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ZkIcon(ZkIcons.Check, tint = c.t1, size = 15.dp)
                        ZkText(
                            acceptLabel(picks.size),
                            style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                            color = c.t1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            ZkDivider()

            // Agenda lines
            rs.forEach { lineReq ->
                val expanded = activeId == lineReq.id
                val lineDraft = uiState.drafts[lineReq.id] ?: remember(lineReq.id, lineReq.blocks) { initialDraft(lineReq) }
                Box(if (lineReq.id == requestedId) Modifier.bringIntoViewRequester(linkedLine) else Modifier) {
                    BundleLineRow(
                        request = lineReq,
                        expanded = expanded,
                        draft = lineDraft,
                        replica = r,
                        meId = meId,
                        now = now,
                        canWrite = canWrite,
                        sending = sendingId == lineReq.id,
                        uploading = uiState.drafts.isUploading(lineReq.id),
                        pictures = pictures,
                        credentials = creds,
                        api = api,
                        ticketCache = ticketCache,
                        mdLinks = mdLinks,
                        onToggle = { activeId = if (expanded) null else lineReq.id },
                        onDraftChange = { uiState.drafts.change(lineReq, it) },
                        onDirectPickChoice = { blockId, optId ->
                            val next = lineDraft.copy(values = lineDraft.values + (blockId to BlockValue.Choice(optId)))
                            answerLineRequest(lineReq, next)
                        },
                        onSend = { answerLineRequest(lineReq, lineDraft) },
                        onDecide = { yes -> answerLineRequest(lineReq, lineDraft, approved = yes) },
                        onReopen = { reopenLine(lineReq) },
                        onWriting = { editing = it },
                        onOpenMedia = { key, swipe ->
                            val raw = mediaOf(lineReq)
                            val items = if (swipe) {
                                raw.map { m -> if (m is MediaItem.Compare && m.key == key) m.copy(initialSwipe = true) else m }
                            } else {
                                raw
                            }
                            val idx = items.indexOfFirst { it.key == key }.coerceAtLeast(0)
                            if (items.isNotEmpty()) openMedia = OpenMedia(items, idx, lineReq)
                        },
                    )
                }
                ZkDivider()
            }

            if (openOf(rs).isEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ZkIcon(ZkIcons.Check, tint = c.t2, size = 16.dp)
                    ZkText(
                        "$askerLabel reads them on its next sync.",
                        style = Zk.type.secondary.copy(fontSize = 14.sp),
                        color = c.t2,
                    )
                }
            }

            Spacer(Modifier.height(48.dp))
        }
        TableBar(editing, toasts.asToaster())
    }

    openMedia?.let { om ->
        val req = om.forRequest
        val d = uiState.drafts[req.id] ?: initialDraft(req)
        MediaViewerDialog(
            items = om.items,
            initialIndex = om.index,
            credentials = creds,
            api = api,
            ticketCache = ticketCache,
            draft = d,
            onPickOption = if (req.state == AgentRequest.PENDING && canWrite) {
                { option -> uiState.drafts.change(req) { it.picking(option) } }
            } else {
                null
            },
            onClose = { openMedia = null },
        )
    }
    PictureViewer(markdownPic, creds) { markdownPic = null }
}

@Composable
private fun BundleLineRow(
    request: AgentRequest,
    expanded: Boolean,
    draft: DecisionDraft,
    replica: com.uesteibar.zirkular.replica.Replica,
    meId: String,
    now: Long,
    canWrite: Boolean,
    sending: Boolean,
    uploading: Boolean,
    pictures: PicturesOf,
    credentials: com.uesteibar.zirkular.api.Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    mdLinks: MarkdownLinks,
    onToggle: () -> Unit,
    onDraftChange: ((DecisionDraft) -> DecisionDraft) -> Unit,
    onDirectPickChoice: (blockId: String, optionId: String) -> Unit,
    onSend: () -> Unit,
    onDecide: (approved: Boolean) -> Unit,
    onReopen: () -> Unit,
    onWriting: (EditorState?) -> Unit,
    onOpenMedia: (key: String, swipe: Boolean) -> Unit,
) {
    val c = Zk.colors
    val done = request.state == AgentRequest.ANSWERED
    val kind = remember(request.blocks) { kindOf(request) }
    val recLabel = remember(request.blocks) {
        val b = answerBlocks(request).firstOrNull()
        when (b) {
            is DecisionBlock.Choice -> b.options.firstOrNull { it.recommended }?.label
            is DecisionBlock.Variants -> b.options.firstOrNull { it.recommended }?.label
            else -> null
        }
    }
    val chevAngle by animateFloatAsState(if (expanded) 90f else 0f, label = "agChev")
    val askerShort = replica.members[request.from]?.short ?: "Agent"

    Column(Modifier.fillMaxWidth()) {
        // Header row
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(vertical = 15.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.padding(top = 6.dp)) { Pips(listOf(request)) }
            ZkIcon(kind.icon, Modifier.padding(top = 2.dp), tint = c.t3, size = 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                ZkText(
                    request.title,
                    style = Zk.type.body.copy(
                        fontSize = 15.sp,
                        fontWeight = if (done) FontWeight.Medium else FontWeight.SemiBold,
                    ),
                    color = if (done) c.t3 else c.t1,
                    maxLines = 3,
                )
                if (done && request.answer != null) {
                    val a = request.answer
                    val byShort = if (a.by == meId) "You" else (replica.members[a.by]?.short ?: "Someone")
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                ZkIcon(
                                    if (!a.words.isNullOrEmpty()) ZkIcons.MessageSquare else ZkIcons.Check,
                                    tint = c.t1,
                                    size = 14.dp,
                                )
                                ZkText(
                                    answerSummary(request),
                                    style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.t1,
                                    maxLines = 2,
                                )
                            }
                            ZkText("$byShort · ${relTime(a.at, now)}", style = Zk.type.caption, color = c.t4)
                        }
                        if (canWrite && mayReopen(a, meId, now)) {
                            Row(
                                Modifier
                                    .heightIn(min = 30.dp)
                                    .clip(CircleShape)
                                    .background(c.hover)
                                    .clickable(role = Role.Button, onClick = onReopen)
                                    .padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                ZkIcon(ZkIcons.Undo2, tint = c.t1, size = 13.dp)
                                ZkText("Reopen", style = Zk.type.caption.copy(fontWeight = FontWeight.SemiBold), color = c.t1)
                            }
                        }
                    }
                } else if (!done && recLabel != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(c.ink))
                        ZkText("Recommended: $recLabel", style = Zk.type.secondary, color = c.t3, maxLines = 2)
                    }
                }
            }
            ZkIcon(
                ZkIcons.ChevronRight,
                Modifier.padding(top = 2.dp).rotate(chevAngle),
                tint = c.t4,
                size = 16.dp,
            )
        }

        // Expanded content
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                if (viewBlocks(request).isNotEmpty()) {
                    ViewBlocksColumn(
                        request = request,
                        replica = replica,
                        credentials = credentials,
                        api = api,
                        ticketCache = ticketCache,
                        links = mdLinks,
                        onOpenMedia = onOpenMedia,
                    )
                    Spacer(Modifier.height(14.dp))
                }
                if (done && request.answer != null) {
                    val a = request.answer
                    val byShort = if (a.by == meId) "You" else (replica.members[a.by]?.short ?: "Someone")
                    SelectionContainer {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.wash)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AnswerWritten(request, replica, credentials, mdLinks)
                            ZkText("$byShort answered ${relTimeLong(a.at, now)}", style = Zk.type.caption, color = c.t3)
                        }
                    }
                } else {
                    AnswerControlsColumn(
                        request = request,
                        draft = draft,
                        enabled = canWrite && !sending,
                        agentShort = askerShort,
                        replica = replica,
                        credentials = credentials,
                        api = api,
                        ticketCache = ticketCache,
                        justSentOptionId = null,
                        onDraftChange = onDraftChange,
                        onDirectPickChoice = onDirectPickChoice,
                        onOpenOptionMedia = { onOpenMedia(it.mediaKey, false) },
                        onWriting = onWriting,
                        uploading = uploading,
                        pictures = { pictures(request, it, mdLinks.onPicture) },
                    )
                    InlineRequestActionBar(
                        request = request,
                        draft = draft,
                        canWrite = canWrite,
                        sending = sending,
                        uploading = uploading,
                        onSend = onSend,
                        onDecide = onDecide,
                    )
                }
            }
        }
    }
}
