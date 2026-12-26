package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.DisposableEffect
import com.uesteibar.zirkular.ui.components.SavedWhileOpen
import com.uesteibar.zirkular.ui.repeat.REPEAT_OPEN_SAVER
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.replica.replicaKey
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.ui.pickers.ADD_RELATION
import com.uesteibar.zirkular.ui.pickers.RelationPickers
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.mentionsOf
import com.uesteibar.zirkular.ui.move.MOVE_LABEL
import com.uesteibar.zirkular.ui.move.moveHold
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.drafts.KeptDrafts
import com.uesteibar.zirkular.ui.drafts.TEXT_KEPT
import com.uesteibar.zirkular.ui.drafts.TEXT_STILL_HERE
import com.uesteibar.zirkular.ui.drafts.notSent
import com.uesteibar.zirkular.ui.drafts.rememberCommentBox
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.SavedCaret
import com.uesteibar.zirkular.ui.editor.readPicked
import com.uesteibar.zirkular.ui.editor.upload
import com.uesteibar.zirkular.replica.pauseOffered
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkIconCluster
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.pickers.PickerFocusState
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.pickers.onFocusSettled
import com.uesteibar.zirkular.ui.pickers.onPickerClosed
import com.uesteibar.zirkular.ui.pickers.onPickerOpened
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.files.FileLoader
import com.uesteibar.zirkular.ui.files.PictureViewer
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.codeCopier
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.PropertyPickers
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.ui.repeat.RepeatOpen
import com.uesteibar.zirkular.ui.repeat.RepeatSheet
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.text.DraftKey
import com.uesteibar.zirkular.text.TextDrafts
import com.uesteibar.zirkular.text.TextPart
import com.uesteibar.zirkular.text.TextTarget
import com.uesteibar.zirkular.text.lastOtherEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val OPEN_ISSUE = "Open"
private const val DISABLED_ALPHA = 0.4f
private const val CLOCK_TICK_MS = 30_000L
private const val UNKNOWN_FILE_TYPE = "application/octet-stream"
private const val COPIED_LINK = "Link copied"
private const val COPIED_KEY = "Key copied"
private const val PICTURE_TYPES = "image/*"
private const val FOCUS_HOLD_FALLBACK_MS = 200L
private const val COMMENT_BAR_ENTER_MS = 180
private const val COMMENT_BAR_EXIT_MS = 140
private val COMMENT_BAR_CLEARANCE = 88.dp

/** For the moment a page has no replica to name: nothing typed then is ever sent. */
private val NO_REPLICA = ReplicaKey("", "")

private sealed interface IssueSavedFocus {
    data class Description(val caret: SavedCaret) : IssueSavedFocus
    data class Comment(val caret: SavedCaret) : IssueSavedFocus
}

/**
 * The issue page, route `issue/{key}`: back and `⋯` over the key and title, the property panel, the text, what
 * hangs off the issue, Activity, and Linear's floating comment bar. [toasts] belong to the shell so that an
 * Undo outlives this page (a delete leaves it at once). Writes run in [writeScope], which also outlives the page:
 * a screen-bound scope would be cancelled by the pop that follows a delete, and the Undo would never be sent.
 */
@Composable
fun IssueScreen(
    key: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toasts: Toaster,
    writeScope: CoroutineScope,
    drafts: TextDrafts,
    kept: KeptDrafts,
    nav: IssueNavTargets,
    onBack: () -> Unit,
    focusCommentId: String? = null,
    forYouComments: Set<String> = emptySet(),
    extraTopActions: List<ZkAction> = emptyList(),
    timelineNewestFirst: Boolean,
    onToggleTimelineOrder: () -> Unit,
    repeatPreview: suspend (RecurrencePreviewBody) -> RecurrencePreview,
    onMoveToProject: () -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val session = replica.activeSession()
    val me = session?.member?.id.orEmpty()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val actions = remember(writes, toasts, writeScope) { IssueActions(writes, toasts, writeScope) }
    val pickerActions = remember(writes, toasts, writeScope) { PropertyActions(writes, toasts, writeScope) }
    val now by produceState(replica.now()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = replica.now()
        }
    }
    LaunchedEffect(key, state.connection) { replica.loadHistory(key) }

    var picture by remember { mutableStateOf<IssueFile?>(null) }
    val issueNav = remember(nav, context, toasts) {
        IssueNav(nav.member, nav.project, nav.issue, nav.request, nav.url, codeCopier(context) { toasts.show(it) }) { picture = it }
    }
    val commentOwner = session?.replicaKey ?: NO_REPLICA
    val commentBox = rememberCommentBox(commentOwner, key, kept, writeScope)
    LaunchedEffect(commentBox) { commentBox.takeOff(writes.here().goneFiles(commentBox.held)) }
    DisposableEffect(commentBox) {
        val pinned = writes.here()
        onDispose {
            // One a comment has by now is not the draft's to delete.
            val posted = replica.state.value.view.files
            commentBox.takeLoose().filter { posted[it]?.commentId == null }.forEach { id -> writeScope.launch { pinned.removeFile(id) } }
        }
    }
    val held = commentBox.hidden
    val ctx = IssueContext(key, r, me, now, session?.credentials, state.writeRefusedReason, issueNav, held)
    val issue = r.issues[key]
    val replicaKey = state.key ?: NO_REPLICA
    fun draftKey(part: TextPart) = DraftKey(replicaKey, TextTarget.Issue, key, part)
    val history = r.history[key].orEmpty()
    val titleField = rememberTextField(
        drafts,
        draftKey(TextPart.Title),
        issue?.title,
        lastOtherEditor(history, TextPart.Title, me),
        actions::saveFailed,
    )
    val descriptionField = rememberTextField(
        drafts,
        draftKey(TextPart.Description),
        issue?.description,
        lastOtherEditor(history, TextPart.Description, me),
        actions::saveFailed,
    )
    val titleEditor = remember(titleField) { TitleEditor(titleField) }
    val descriptionEditor = rememberDescriptionEditor(descriptionField)
    val commentEditor = commentBox.editor

    var open by rememberSaveable(key) { mutableStateOf<Property?>(null) }
    var repeatOpen by rememberSaveable(key, stateSaver = REPEAT_OPEN_SAVER) { mutableStateOf<RepeatOpen?>(null) }
    var pickerFocus by remember(key) { mutableStateOf(PickerFocusState<IssueSavedFocus>()) }
    var menu by remember { mutableStateOf(false) }
    // A new relation: first its kind, then the other issue.
    var choosingRelation by rememberSaveable(key) { mutableStateOf(false) }
    var relation by rememberSaveable(key) { mutableStateOf<RelationKind?>(null) }
    val pickerOpen = open != null || choosingRelation || relation != null

    fun currentSavedFocus(): IssueSavedFocus? =
        descriptionEditor.captureCaret()?.let { IssueSavedFocus.Description(it) }
            ?: commentEditor.captureCaret()?.let { IssueSavedFocus.Comment(it) }

    fun holdFocus(searches: Boolean) {
        pickerFocus = onPickerOpened(pickerFocus, currentSavedFocus(), searches)
    }

    fun openPicker(property: Property) {
        holdFocus(property.hasSearchField)
        open = property
    }

    fun chooseRelation() {
        holdFocus(searches = false)
        choosingRelation = true
    }

    fun closePicker() {
        open = null
        choosingRelation = false
        relation = null
        val result = onPickerClosed(pickerFocus, currentSavedFocus())
        pickerFocus = result.state
        when (val target = result.restore) {
            is IssueSavedFocus.Description -> descriptionEditor.restoreCaret(target.caret)
            is IssueSavedFocus.Comment -> commentEditor.restoreCaret(target.caret)
            null -> Unit
        }
    }

    LaunchedEffect(pickerOpen, descriptionEditor.isFocused, commentEditor.isFocused) {
        pickerFocus = onFocusSettled(
            pickerFocus,
            pickerOpen = pickerOpen,
            hasLiveFocus = descriptionEditor.isFocused || commentEditor.isFocused,
        )
        if (!pickerOpen && pickerFocus.held != null) {
            delay(FOCUS_HOLD_FALLBACK_MS)
            pickerFocus = pickerFocus.copy(held = null)
        }
    }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var wasImeVisible by remember(key) { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (wasImeVisible && !imeVisible && !pickerOpen && (descriptionEditor.isFocused || titleEditor.isFocused || commentEditor.isFocused)) {
            focusManager.clearFocus()
        }
        wasImeVisible = imeVisible
    }
    var addingSub by rememberSaveable(key) { mutableStateOf(false) }
    var pendingSubs by remember(key) { mutableStateOf(emptyList<String>()) }
    var linking by rememberSaveable(key) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var pictureFor by remember { mutableStateOf<EditorState?>(null) }
    val scroll = rememberScrollState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { attach(context, uri, key, actions) }
    }
    fun pictureInto(editor: EditorState, uri: Uri) {
        val forComment = editor === commentEditor
        editor.upload(
            scope, context, uri,
            send = { writes.uploadFile(key, it.name, it.type, it.bytes) },
            onRefused = { toasts.show(it) },
            // A picture for a comment is held: the comment will own it once sent.
            onUploaded = { if (forComment) commentBox.held = commentBox.held + it.id },
        )
    }
    // The comment bar's paperclip: the files wait in the box, and the comment owns them once sent.
    val commentFiles = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        uris.forEach { uri ->
            commentBox.attach(
                scope,
                read = { readPicked(context, uri) },
                send = { writes.uploadFile(key, it.name, it.type, it.bytes) },
                onRefused = { toasts.show(it) },
            )
        }
    }
    val pictures = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = pictureFor
        if (uri != null && target != null) pictureInto(target, uri)
    }
    fun download(file: IssueFile) {
        val creds = ctx.credentials ?: return
        scope.launch {
            val ok = FileLoader.download(context, creds, com.uesteibar.zirkular.replica.fileHref(file), file.name, file.type)
            toasts.show(if (ok) "Saved ${file.name} to Downloads" else "Could not download ${file.name}")
        }
    }
    fun copy(label: String, text: String, done: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toasts.show(done)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = ZkDimens.page, vertical = 8.dp).height(ZkDimens.control),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
                Spacer(Modifier.weight(1f))
                if (extraTopActions.isNotEmpty()) {
                    ZkIconCluster(extraTopActions)
                    Spacer(Modifier.width(8.dp))
                }
                if (issue != null) {
                    Box {
                        ZkIconButton(ZkIcons.Ellipsis, "More", { menu = true })
                        ZkPopoverMenu(menu, { menu = false }) {
                            ZkPopoverItem("Copy link", icon = ZkIcons.Link, onClick = {
                                menu = false
                                copy("Link", session?.server.orEmpty().trimEnd('/') + "/issue/" + key, COPIED_LINK)
                            })
                            ZkPopoverItem("Copy key", icon = ZkIcons.Copy, onClick = {
                                menu = false
                                copy("Key", key, COPIED_KEY)
                            })
                            if (ctx.canWrite) {
                                val hold = moveHold(r, key, now)
                                ZkPopoverItem(
                                    MOVE_LABEL,
                                    icon = ZkIcons.FolderInput,
                                    note = hold,
                                    modifier = if (hold != null) Modifier.alpha(DISABLED_ALPHA) else Modifier,
                                    onClick = {
                                        if (hold == null) {
                                            menu = false
                                            onMoveToProject()
                                        }
                                    },
                                )
                                ZkPopoverItem(ADD_RELATION, icon = ZkIcons.Plus, onClick = {
                                    menu = false
                                    chooseRelation()
                                })
                                ZkPopoverItem("Attach file", icon = ZkIcons.Paperclip, onClick = {
                                    menu = false
                                    picker.launch("*/*")
                                })
                                val paused = !issue.pausedBy.isNullOrEmpty()
                                if (paused) {
                                    ZkPopoverItem("Resume issue", icon = ZkIcons.Play, onClick = { menu = false; actions.resume(key) })
                                } else if (issue.claim != null || pauseOffered(r, key)) {
                                    ZkPopoverItem("Pause issue", icon = ZkIcons.Pause, onClick = { menu = false; actions.pause(key) })
                                }
                                if (issue.claim != null && ctx.iAmHuman) {
                                    ZkPopoverItem("Release claim", icon = ZkIcons.RotateCcw, onClick = { menu = false; actions.release(key) })
                                }
                                ZkPopoverDivider()
                                ZkPopoverItem("Delete issue", icon = ZkIcons.Trash2, strong = true, onClick = { menu = false; confirmDelete = true })
                            }
                        }
                    }
                }
            }

            if (issue == null) {
                ZkEmptyState(ZkIcons.Search, "Issue not found", message = "$key is not here. It may have been deleted.")
            } else {
                val zone = rememberNow().zone
                val timeline = remember(history, r.mentions, r.files, r.requests, key, held, timelineNewestFirst, zone) {
                    timeline(activityItems(history, key, held, r.requests, zone), mentionsOf(r, key), newestFirst = timelineNewestFirst)
                }
                val heldFocus = when (pickerFocus.held) {
                    is IssueSavedFocus.Description -> IssueFocus.Description
                    is IssueSavedFocus.Comment -> IssueFocus.Comment
                    null -> null
                }
                val resolvedFocus = resolveIssueFocus(
                    titleFocused = titleEditor.isFocused,
                    descriptionFocused = descriptionEditor.isFocused,
                    commentFocused = commentEditor.isFocused,
                    inlineEntryFocused = addingSub || linking,
                    pendingCommentFocus = commentEditor.focusRequest != null,
                    heldWhilePickerOpen = heldFocus,
                )
                val bottomOwner = bottomOwnerFor(resolvedFocus)
                val active = when (bottomOwner.formattingOwner) {
                    ActiveIssueEditor.Description -> descriptionEditor
                    ActiveIssueEditor.Comment -> commentEditor
                    null -> null
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(scroll)
                            .clickable(remember { MutableInteractionSource() }, null) { focusManager.clearFocus() },
                    ) {
                        IssueTitle(
                            issue,
                            editor = titleEditor.takeIf { ctx.canWrite || titleField.focused || titleField.unsaved != null },
                            onNext = { descriptionEditor.focusEnd() },
                            title = titleField.shown,
                            above = { BlockedLine(key, ctx) },
                        ) {
                            AlsoEdited(titleField, r.members) { ZkText(it, style = Zk.type.heading) }
                        }
                        PropertyPanel(issue, ctx, actions, onOpen = ::openPicker, onRepeat = { repeatOpen = RepeatOpen(it) })
                        WaitingBanner(issue, ctx)
                        ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 8.dp))
                        Spacer(Modifier.height(8.dp))
                        DescriptionSection(ctx, descriptionField, descriptionEditor, onPicture = { pictureInto(descriptionEditor, it) })
                        AlsoEdited(descriptionField, r.members, Modifier.padding(horizontal = ZkDimens.page)) {
                            Markdown(it, r, ctx.credentials, issueNav.links)
                        }
                        SubIssues(issue, ctx, addingSub, pendingSubs, { addingSub = it }, { title ->
                            pendingSubs = pendingSubs + title
                            actions.addSubIssue(issue, title) { pendingSubs = pendingSubs - title }
                        })
                        Relations(issue, ctx, onAdd = ::chooseRelation, onRemove = pickerActions::unlink)
                        Attachments(issue, ctx, onDownload = ::download, onRemove = { actions.removeFile(it.id, it.name) })
                        PullRequests(issue, ctx, linking, { linking = it }, onLink = { actions.linkPullRequest(key, it) }, onUnlink = { actions.unlinkPullRequest(key, it) })
                        ActivityView(
                            timeline,
                            ctx,
                            onReply = { c ->
                                commentBox.reply = ReplyTarget(c.id, c.authorId, ctx.name(c.authorId))
                                commentEditor.focusEnd()
                            },
                            onDownload = ::download,
                            forYouComments = forYouComments,
                            focusCommentId = focusCommentId,
                            page = scroll,
                            newestFirst = timelineNewestFirst,
                            onToggleOrder = onToggleTimelineOrder,
                        )
                        Spacer(Modifier.height(COMMENT_BAR_CLEARANCE))
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = bottomOwner.showCommentBar,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(tween(COMMENT_BAR_ENTER_MS)) + slideInVertically(tween(COMMENT_BAR_ENTER_MS)) { it / 2 },
                        exit = fadeOut(tween(COMMENT_BAR_EXIT_MS)) + slideOutVertically(tween(COMMENT_BAR_EXIT_MS)) { it / 2 },
                    ) {
                        val bg = Zk.colors.bg
                        Column(
                            Modifier
                                .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg.copy(alpha = 0.92f), bg)))
                                .padding(bottom = navigationBarPadding()),
                        ) {
                        commentBox.note?.let {
                            ZkText(
                                it,
                                Modifier.fillMaxWidth().background(bg).padding(horizontal = ZkDimens.page, vertical = 6.dp),
                                style = Zk.type.secondary,
                                color = Zk.colors.t2,
                                maxLines = 4,
                            )
                        }
                        CommentBar(
                            editor = commentEditor,
                            replica = r,
                            credentials = ctx.credentials,
                            links = issueNav.links,
                            onPicture = { pictureInto(commentEditor, it) },
                            reply = commentBox.reply,
                            onClearReply = { commentBox.reply = null },
                            files = commentBox.attachedFiles,
                            attaching = commentBox.attaching,
                            onRemoveFile = { file ->
                                commentBox.detach(file.id)
                                // A send the server took but never confirmed leaves a chip for a file its comment owns.
                                if (r.files[file.id]?.commentId == null) actions.discardFiles(listOf(file.id))
                            },
                            canSend = commentBox.canSend,
                            canWrite = ctx.canWrite,
                            onAttach = { commentFiles.launch("*/*") },
                            onSend = send@{
                                // A second tap can land before the button has seen the bar empty.
                                if (!commentBox.canSend) return@send
                                val reply = commentBox.reply
                                val out = commentBox.sending()
                                val unused = out.held - out.owned.toSet()
                                kept.sendingComments[commentOwner to key] = commentBox
                                actions.comment(key, out.text.trim(), reply?.commentId, reply?.authorId, out.owned) { refused ->
                                    if (refused == null) {
                                        actions.discardFiles(unused)
                                    } else {
                                        // Open leads to this issue only while its workspace is the one on screen.
                                        val here = replica.activeSession()?.replicaKey == commentOwner
                                        when {
                                            !commentBox.left -> toasts.show(notSent("your comment", refused, TEXT_STILL_HERE))
                                            here -> toasts.showAction(notSent("your comment on $key", refused, TEXT_KEPT), OPEN_ISSUE, "unsent-comment:$commentOwner/$key") {
                                                nav.issue(key)
                                            }
                                            else -> toasts.show(notSent("your comment on $key", refused, TEXT_KEPT))
                                        }
                                    }
                                    commentBox.sent(out, refused == null)
                                    if (!commentBox.sending) kept.sendingComments.remove(commentOwner to key, commentBox)
                                }
                            },
                        )
                        }
                    }
                }
                EditorBar(
                    active,
                    r,
                    onPicture = if (ctx.canWrite) ({ pictureFor = active; pictures.launch(PICTURE_TYPES) }) else null,
                    visible = active != null,
                )
            }
        }
        PropertyPickers(
            open = open.takeIf { !leaving },
            key = key,
            replica = r,
            me = me,
            writeRefusedReason = state.writeRefusedReason,
            actions = pickerActions,
            onDismiss = ::closePicker,
        )
        RelationPickers(
            choosingKind = choosingRelation && !leaving,
            kind = relation.takeIf { !leaving },
            key = key,
            replica = r,
            writeRefusedReason = state.writeRefusedReason,
            onKind = {
                holdFocus(searches = true)
                choosingRelation = false
                relation = it
            },
            onPick = { kind, other -> pickerActions.addRelation(key, kind, other) },
            onDismiss = ::closePicker,
        )
        ZkConfirmSheet(
            visible = confirmDelete,
            title = "Delete $key?",
            message = "You can undo it for a few seconds.",
            confirmLabel = "Delete",
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                leaving = true
                actions.delete(key)
                onBack()
            },
        )
        SavedWhileOpen(repeatOpen != null) {
            RepeatSheet(
                open = repeatOpen.takeIf { !leaving },
                replica = replica,
                writes = writes,
                preview = repeatPreview,
                writeScope = writeScope,
                toaster = toasts,
                onDismiss = { repeatOpen = null },
                onOpenRecurrence = nav.recurrence,
            )
        }
        PictureViewer(picture, ctx.credentials) { picture = null }
    }
}

@Composable
private fun navigationBarPadding() = with(androidx.compose.ui.platform.LocalDensity.current) {
    // The keyboard already lifts the bar; the system bar only matters while it is closed.
    if (WindowInsets.ime.getBottom(this) > 0) 0.dp else WindowInsets.navigationBars.getBottom(this).toDp()
}

/** The routes the page can open. The shell turns each into a navigation. */
class IssueNavTargets(
    val member: (String) -> Unit,
    val project: (String) -> Unit,
    val issue: (String) -> Unit,
    val request: (String) -> Unit,
    val url: (String) -> Unit,
    val recurrence: (projectId: String, id: String) -> Unit = { _, _ -> },
)

private suspend fun attach(context: Context, uri: Uri, key: String, actions: IssueActions) {
    val resolver = context.contentResolver
    val (name, bytes) = withContext(Dispatchers.IO) {
        val label = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "file"
        label to resolver.openInputStream(uri)?.use { it.readBytes() }
    }
    if (bytes != null) actions.attach(key, name, resolver.getType(uri) ?: UNKNOWN_FILE_TYPE, bytes)
}
