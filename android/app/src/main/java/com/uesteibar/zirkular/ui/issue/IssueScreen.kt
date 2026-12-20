package com.uesteibar.zirkular.ui.issue

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.mentionsOf
import com.uesteibar.zirkular.replica.referencedFileIds
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.EditorState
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
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.files.FileLoader
import com.uesteibar.zirkular.ui.files.PictureViewer
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.PropertyPickers
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CLOCK_TICK_MS = 30_000L
private const val UNKNOWN_FILE_TYPE = "application/octet-stream"
private const val COPIED_LINK = "Link copied"
private const val COPIED_KEY = "Key copied"
private const val PICTURE_TYPES = "image/*"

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
    nav: IssueNavTargets,
    onBack: () -> Unit,
    focusCommentId: String? = null,
    forYouComments: Set<String> = emptySet(),
    extraTopActions: List<ZkAction> = emptyList(),
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val session = replica.activeSession()
    val me = session?.member?.id.orEmpty()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val actions = remember(writes, toasts, writeScope) { IssueActions(writes, toasts, writeScope) }
    val pickerActions = remember(replica, writes, toasts, writeScope) { PropertyActions(replica, writes, toasts, writeScope) }
    val now by produceState(replica.now()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = replica.now()
        }
    }
    LaunchedEffect(key, state.connection) { replica.loadHistory(key) }

    var picture by remember { mutableStateOf<IssueFile?>(null) }
    val issueNav = remember(nav) {
        IssueNav(nav.member, nav.project, nav.issue, nav.request, nav.url) { picture = it }
    }
    var held by remember(key) { mutableStateOf(emptySet<String>()) }
    val ctx = IssueContext(key, r, me, now, session?.credentials, state.writeRefusedReason, issueNav, held)
    val issue = r.issues[key]
    val descriptionEditor = rememberDescriptionEditor(key, issue?.description, actions, writeScope)
    val commentEditor = remember(key) { EditorState("", scope) }

    var open by remember(key) { mutableStateOf<Property?>(null) }
    var menu by remember { mutableStateOf(false) }
    var addingSub by remember(key) { mutableStateOf(false) }
    var pendingSubs by remember(key) { mutableStateOf(emptyList<String>()) }
    var linking by remember(key) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var reply by remember(key) { mutableStateOf<ReplyTarget?>(null) }
    var sending by remember { mutableStateOf(false) }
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
            onUploaded = { if (forComment) held = held + it.id },
        )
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
                val history = r.history[key].orEmpty()
                val timeline = remember(history, r.mentions, r.files, key, held) {
                    timeline(activityItems(history, key, held), mentionsOf(r, key), newestFirst = false)
                }
                Column(Modifier.weight(1f).verticalScroll(scroll)) {
                    IssueTitle(issue)
                    PropertyPanel(issue, ctx, actions, onOpen = { open = it })
                    WaitingBanner(issue, ctx)
                    ZkWriteDisabledNote(state.writeRefusedReason, Modifier.padding(horizontal = ZkDimens.page, vertical = 8.dp))
                    Spacer(Modifier.height(8.dp))
                    DescriptionSection(issue, ctx, descriptionEditor, onPicture = { pictureInto(descriptionEditor, it) })
                    SubIssues(issue, ctx, addingSub, pendingSubs, { addingSub = it }, { title ->
                        pendingSubs = pendingSubs + title
                        actions.addSubIssue(issue, title) { pendingSubs = pendingSubs - title }
                    })
                    Relations(issue, ctx)
                    Attachments(issue, ctx, onDownload = ::download, onRemove = { actions.removeFile(it.id, it.name) })
                    PullRequests(issue, ctx, linking, { linking = it }, onLink = { actions.linkPullRequest(key, it) }, onUnlink = { actions.unlinkPullRequest(key, it) })
                    ActivityView(
                        timeline,
                        ctx,
                        onReply = { c ->
                            reply = ReplyTarget(c.id, c.authorId, ctx.name(c.authorId))
                            commentEditor.focusEnd()
                        },
                        onDownload = ::download,
                        forYouComments = forYouComments,
                        focusCommentId = focusCommentId,
                    )
                    Spacer(Modifier.height(24.dp))
                }
                val active = listOf(descriptionEditor, commentEditor).firstOrNull { it.isFocused }
                CommentBar(
                    editor = commentEditor,
                    replica = r,
                    credentials = ctx.credentials,
                    links = issueNav.links,
                    onPicture = { pictureInto(commentEditor, it) },
                    reply = reply,
                    onClearReply = { reply = null },
                    canWrite = ctx.canWrite,
                    sending = sending,
                    onAttach = { picker.launch("*/*") },
                    onSend = {
                        val text = commentEditor.markdown.trim()
                        val used = referencedFileIds(text)
                        val kept = held.filter { it in used }
                        sending = true
                        actions.comment(key, text, reply?.commentId, reply?.authorId, kept) { ok ->
                            sending = false
                            if (ok) {
                                commentEditor.load("")
                                actions.discardFiles(held - kept.toSet())
                                held = emptySet()
                                reply = null
                            }
                        }
                    },
                    modifier = Modifier.padding(bottom = navigationBarPadding()),
                )
                EditorBar(active, r, onPicture = if (ctx.canWrite) ({ pictureFor = active; pictures.launch(PICTURE_TYPES) }) else null)
            }
        }
        PropertyPickers(
            open = open.takeIf { !leaving },
            key = key,
            replica = r,
            me = me,
            writeRefusedReason = state.writeRefusedReason,
            actions = pickerActions,
            onDismiss = { open = null },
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
