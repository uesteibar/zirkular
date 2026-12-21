package com.uesteibar.zirkular.ui.newissue

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkChipLook
import com.uesteibar.zirkular.ui.components.ZkChipTray
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkSendButton
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.daily.newIssueDueChipLabel
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.editor.SavedCaret
import com.uesteibar.zirkular.ui.editor.upload
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.pickers.PickerFocusState
import com.uesteibar.zirkular.ui.pickers.onFocusSettled
import com.uesteibar.zirkular.ui.pickers.onPickerClosed
import com.uesteibar.zirkular.ui.pickers.onPickerOpened
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Where the sheet was opened from: the page decides the project, the epic and who the issue starts with. Each
 * opening is its own instance, so that what one opening typed is not there in the next.
 */
class NewIssueOrigin(
    val project: String? = null,
    val epic: String? = null,
    val onMyIssues: Boolean = false,
    val dueDate: String? = null,
)

private const val PICTURE_TYPES = "image/*"
private const val TITLE_PLACEHOLDER = "Issue title"
private const val DESCRIPTION_PLACEHOLDER = "Description…"
private const val WAITING_FOR_UPLOADS = "Waiting for uploads to finish"
private const val FOCUS_HOLD_FALLBACK_MS = 200L
private val NO_LINKS = MarkdownLinks({}, {}, {}, {}, {})

private sealed interface NewIssueFocus {
    data object Title : NewIssueFocus
    data class Description(val caret: SavedCaret) : NewIssueFocus
}

/**
 * Linear's new-issue sheet: a title, the description in the block editor, the property chips and the
 * formatting row above the keyboard. Pictures pasted or picked wait on the server for the issue; closing
 * the sheet in any way deletes what the issue did not take. [onCreated] gets the new issue's key.
 */
@Composable
fun NewIssueSheet(
    origin: NewIssueOrigin?,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    credentials: Credentials?,
    me: String,
    writeScope: CoroutineScope,
    onCreated: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    // The form lives as long as the sheet is on screen, so a new opening starts from nothing.
    var shown by remember { mutableStateOf(origin) }
    if (origin != null) shown = origin
    val form = shown ?: return
    var draft by remember(form) { mutableStateOf(startDraft(r, me, form.project, form.onMyIssues, form.epic, form.dueDate)) }
    var title by remember(form) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val editor = remember(form) { EditorState("", scope) }
    val pending = remember(form) { mutableStateListOf<PendingFile>() }
    val extraLabels = remember(form) { mutableStateListOf<String>() }
    var open by remember { mutableStateOf<DraftProperty?>(null) }
    var titleFocused by remember(form) { mutableStateOf(false) }
    var pickerFocus by remember(form) { mutableStateOf(PickerFocusState<NewIssueFocus>()) }
    var busy by remember(form) { mutableStateOf(false) }
    var error by remember(form) { mutableStateOf<String?>(null) }
    val closed = remember(form) { booleanArrayOf(false) }
    val created = remember(form) { booleanArrayOf(false) }
    val context = LocalContext.current
    val titleFocus = remember { FocusRequester() }

    fun currentFocus(): NewIssueFocus? = when {
        titleFocused -> NewIssueFocus.Title
        else -> editor.captureCaret()?.let { NewIssueFocus.Description(it) }
    }
    fun openPicker(property: DraftProperty) {
        pickerFocus = onPickerOpened(pickerFocus, currentFocus(), property.hasSearchField)
        open = property
    }
    fun closePicker() {
        open = null
        val result = onPickerClosed(pickerFocus, currentFocus())
        pickerFocus = result.state
        when (val target = result.restore) {
            NewIssueFocus.Title -> try {
                titleFocus.requestFocus()
            } catch (_: IllegalStateException) {
                // Title field not attached.
            }
            is NewIssueFocus.Description -> editor.restoreCaret(target.caret)
            null -> Unit
        }
    }

    // Whatever the issue did not take is deleted, however the sheet closes.
    fun release() {
        if (closed[0]) return
        closed[0] = true
        open = null
        pickerFocus = PickerFocusState()
        if (!created[0]) pending.toList().forEach { writeScope.launch { writes.removeFile(it.id) } }
    }
    fun dismiss() {
        release()
        onDismiss()
    }
    DisposableEffect(form) { onDispose(::release) }
    LaunchedEffect(open, titleFocused, editor.isFocused) {
        pickerFocus = onFocusSettled(pickerFocus, pickerOpen = open != null, hasLiveFocus = titleFocused || editor.isFocused)
        if (open == null && pickerFocus.held != null) {
            delay(FOCUS_HOLD_FALLBACK_MS)
            pickerFocus = pickerFocus.copy(held = null)
        }
    }

    fun pictureInto(uri: Uri) {
        editor.upload(
            writeScope, context, uri,
            send = { writes.uploadPendingFile(it.name, it.type, it.bytes) },
            onRefused = { error = it },
            onUploaded = { file ->
                if (closed[0]) writeScope.launch { writes.removeFile(file.id) }
                else pending.add(PendingFile(file.id, inline = mediaKind(file) != null))
            },
        )
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) pictureInto(uri) }

    val refused = state.writeRefusedReason
    val ready = canCreate(title, uploading = editor.isUploading, busy = busy) && refused == null
    fun create() {
        if (!ready) return
        busy = true
        error = null
        val text = editor.markdown.trim()
        val sorted = sortPending(pending.toList(), text)
        writeScope.launch {
            when (val result = writes.createIssue(draft.toRequest(title, text, sorted.link))) {
                is WriteResult.Ok -> {
                    created[0] = true
                    release()
                    sorted.discard.forEach { writes.removeFile(it) }
                    onCreated(result.value.key)
                }
                is WriteResult.Refused -> {
                    error = result.message
                    busy = false
                }
            }
        }
    }

    ZkSheet(
        visible = origin != null,
        onDismiss = ::dismiss,
        header = {
            ZkSheetHeader(
                onClose = ::dismiss,
                center = {
                    ZkChip(
                        onClick = { openPicker(DraftProperty.Project) },
                        label = r.projects[draft.project]?.name.orEmpty(),
                        leading = { ZkProjectIcon(r.projects[draft.project]) },
                        trailingIcon = ZkIcons.ChevronDown,
                        look = ZkChipLook.Floating,
                    )
                },
                action = { ZkSendButton(::create, enabled = ready) },
            )
        },
        footer = {
            Column {
                ZkWriteDisabledNote(refused)
                error?.let { ZkText(it, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t2, maxLines = 3) }
                if (editor.isUploading) {
                    ZkText(WAITING_FOR_UPLOADS, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3)
                }
                if (editor.trigger == null) {
                    ChipTray(draft, r, extraLabels.toList(), ::openPicker)
                    Spacer(Modifier.height(8.dp))
                }
                val showEditorBar = editor.isFocused || pickerFocus.held is NewIssueFocus.Description
                EditorBar(editor, r, onPicture = { picker.launch(PICTURE_TYPES) }, visible = showEditorBar)
            }
        },
    ) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .clickable(remember { MutableInteractionSource() }, null, onClick = editor::focusEnd)
                .padding(horizontal = ZkDimens.page),
        ) {
            LaunchedEffect(form) {
                try {
                    titleFocus.requestFocus()
                } catch (_: IllegalStateException) {
                    // Title field not attached.
                }
            }
            TitleField(title, { title = it }, titleFocus, onFocusChanged = { titleFocused = it }, onNext = editor::focusEnd)
            Spacer(Modifier.height(8.dp))
            RichEditor(editor, r, credentials, NO_LINKS, followLinks = false, placeholder = DESCRIPTION_PLACEHOLDER, onPicture = ::pictureInto)
            Spacer(Modifier.height(24.dp))
        }
    }
    DraftPickers(
        open = open,
        draft = draft,
        r = r,
        me = me,
        labels = r.labels + extraLabels,
        onDraft = { draft = it },
        onNewLabel = { name ->
            extraLabels.add(name)
            draft = draft.withLabelToggled(name)
        },
        onDismiss = ::closePicker,
    )
}

@Composable
private fun TitleField(
    value: String,
    onChange: (String) -> Unit,
    focus: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onNext: () -> Unit,
) {
    val c = Zk.colors
    BasicTextField(
        value = value,
        onValueChange = { onChange(it.replace("\n", " ")) },
        modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocusChanged(it.isFocused) },
        textStyle = Zk.type.title.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) ZkText(TITLE_PLACEHOLDER, style = Zk.type.title, color = c.t4)
                inner()
            }
        },
    )
}

/** Status, assignee, epic, complexity and the labels, in Linear's tray above the keyboard. */
@Composable
private fun ChipTray(draft: NewIssueDraft, r: com.uesteibar.zirkular.replica.Replica, extra: List<String>, open: (DraftProperty) -> Unit) {
    val assignee = draft.assignee?.let { r.members[it] }
    val epic = draft.epic?.let { r.epics[it] }
    val today = remember { LocalDate.now() }
    ZkChipTray {
        ZkChip(
            { open(DraftProperty.Status) },
            label = STATUS_LABEL.getValue(draft.status),
            leading = { StatusGlyph(IssueStatus.entries.first { it.wire == draft.status }, size = 16.dp) },
        )
        ZkChip(
            { open(DraftProperty.Assignee) },
            label = assignee?.short ?: "Assignee",
            icon = ZkIcons.UserRound.takeIf { assignee == null },
            leading = assignee?.let { { ZkAvatar(it, size = 16.dp) } },
            placeholder = assignee == null,
        )
        ZkChip(
            { open(DraftProperty.Due) },
            label = draft.dueDate?.let { newIssueDueChipLabel(it, today) } ?: "Due date",
            icon = ZkIcons.Calendar,
            placeholder = draft.dueDate == null,
        )
        ZkChip({ open(DraftProperty.Epic) }, label = epic?.name ?: "Epic", icon = ZkIcons.Layers, placeholder = epic == null)
        ZkChip(
            { open(DraftProperty.Complexity) },
            label = draft.complexity?.let { COMPLEXITY_LABEL.getValue(it) } ?: "Complexity",
            icon = ZkIcons.Gauge,
            placeholder = draft.complexity == null,
        )
        draft.labels.forEach { label ->
            ZkChip({ open(DraftProperty.Labels) }, label = label, leading = { LabelDot() })
        }
        ZkChip(
            { open(DraftProperty.Labels) },
            label = if (draft.labels.isEmpty()) "Label" else null,
            icon = ZkIcons.Plus,
            placeholder = draft.labels.isEmpty(),
        )
    }
}

@Composable
private fun LabelDot() {
    Box(Modifier.size(10.dp).border(BorderStroke(1.5.dp, Zk.colors.t3), CircleShape))
}
