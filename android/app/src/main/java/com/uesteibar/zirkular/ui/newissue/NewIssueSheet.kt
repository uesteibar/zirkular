package com.uesteibar.zirkular.ui.newissue

import androidx.compose.runtime.saveable.rememberSaveable
import com.uesteibar.zirkular.ui.components.SavedWhileOpen
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.repeat.REPEAT_OPEN_SAVER
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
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
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.api.RecurrenceRead
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.drafts.notCreated
import com.uesteibar.zirkular.ui.drafts.createError
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.components.ZkToastHost
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.drafts.KeptDrafts
import com.uesteibar.zirkular.ui.drafts.Made
import com.uesteibar.zirkular.ui.drafts.NewIssueOpening
import com.uesteibar.zirkular.ui.drafts.rememberDiscard
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import com.uesteibar.zirkular.ui.drafts.rememberNewIssueForm
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkChipLook
import com.uesteibar.zirkular.ui.components.ZkChipTray
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkSendButton
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.daily.rememberToday
import com.uesteibar.zirkular.ui.editor.DrawnMark
import com.uesteibar.zirkular.ui.editor.DueMark
import com.uesteibar.zirkular.ui.editor.LocalDueMarks
import com.uesteibar.zirkular.ui.editor.TextLayoutHolder
import com.uesteibar.zirkular.ui.editor.dueTap
import com.uesteibar.zirkular.ui.editor.dueWords
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.editor.SavedCaret
import com.uesteibar.zirkular.ui.editor.upload
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.WaitingNote
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.recurring.dayTitle
import com.uesteibar.zirkular.ui.repeat.RepeatOpen
import com.uesteibar.zirkular.ui.repeat.RepeatSheet
import com.uesteibar.zirkular.ui.repeat.RepeatTarget
import com.uesteibar.zirkular.ui.repeat.firstDay
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.pickers.PickerFocusState
import com.uesteibar.zirkular.ui.pickers.onFocusSettled
import com.uesteibar.zirkular.ui.pickers.onPickerClosed
import com.uesteibar.zirkular.ui.pickers.onPickerOpened
import com.uesteibar.zirkular.ui.shell.IssuePicks
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.ui.views.FilledPicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/**
 * Where the sheet was opened from: the page decides the project and what the issue starts with. Each
 * opening is its own instance, so that what one opening typed is not there in the next.
 */
class NewIssueOrigin(
    val project: String? = null,
    val onMyIssues: Boolean = false,
    val dueDate: String? = null,
    /** Opens the Repeat sheet at once: a new recurring issue. */
    val repeatFirst: Boolean = false,
    /** Set by "Give it an issue": also over a kept draft. */
    val picks: IssuePicks? = null,
    /** The status of the board column it was opened from; null from a page with no board on screen. */
    val status: String? = null,
    /** What the filters of the page give. */
    val filled: FilledPicks = FilledPicks(),
)

/** Keeps the sheet open across process death; what was typed in it is [NewIssueForm]'s. */
val NEW_ISSUE_ORIGIN_SAVER = Saver<NewIssueOrigin?, Any>(
    save = { o ->
        o?.let { arrayListOf(it.project, it.filled.epic, it.onMyIssues, it.dueDate, it.repeatFirst, it.picks?.assignee, it.picks?.project, it.status) + it.filled.run { listOf(status, assignee, label, dueDate, complexity) } }
    },
    restore = { saved ->
        val values = saved as List<*>
        val (project, epic, mine, due, repeat) = values
        // The state an older version of the app saved has no picks, no status and nothing filled.
        val picks = (values.getOrNull(5) as String?)?.let { IssuePicks(assignee = it, project = values[6] as String) }
        fun text(at: Int) = values.getOrNull(at) as String?
        val filled = FilledPicks(status = text(8), assignee = text(9), epic = epic as String?, label = text(10), dueDate = text(11), complexity = text(12))
        NewIssueOrigin(project as String?, mine as Boolean, due as String?, repeat as Boolean, picks, text(7), filled)
    },
)

private const val PICTURE_TYPES = "image/*"
private const val TITLE_PLACEHOLDER = "Issue title"
private const val DESCRIPTION_PLACEHOLDER = "Description…"
private const val WAITING_FOR_UPLOADS = "Waiting for uploads to finish"
private const val FOCUS_HOLD_FALLBACK_MS = 200L
private const val NEW_RECURRING = "New recurring issue"
private const val EACH_PERIOD = "Each period makes a copy in Todo, due that day."
private const val CREATE_RECURRING = "Create recurring issue"
private const val NEW_IN_WAITING = "New issue in Waiting"
private const val CREATE_IN_WAITING = "Create issue"
private const val DISCARD_DRAFT = "Discard draft"
private const val DRAFT_DISCARDED = "Draft discarded"

/** There is one draft to bring back: a newer discard takes the place of the older offer, which ends. */
internal const val DISCARDED_DRAFT = "discarded-draft"
private const val UNDO = "Undo"
private val NO_LINKS = MarkdownLinks({}, {}, {}, {}, {}, {})

private sealed interface NewIssueFocus {
    data object Title : NewIssueFocus
    data class Description(val caret: SavedCaret) : NewIssueFocus
}

/**
 * Linear's new-issue sheet: a title, the description in the block editor, the property chips and the
 * formatting row above the keyboard. What is in it is [owner]'s draft until the server made the issue: closing
 * keeps it, pictures and all. [onCreated] gets the new issue's key.
 */
@Composable
fun NewIssueSheet(
    origin: NewIssueOrigin?,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    credentials: Credentials?,
    owner: ReplicaKey,
    me: String,
    drafts: KeptDrafts,
    writeScope: CoroutineScope,
    onCreated: (String) -> Unit,
    onDismiss: () -> Unit,
    preview: suspend (RecurrencePreviewBody) -> RecurrencePreview,
    toasts: ZkToastState,
    onRecurringCreated: (RecurrenceRead, firstDay: String?) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    // The form lives as long as the sheet is on screen, so a new opening starts from nothing.
    var shown by remember { mutableStateOf(origin) }
    if (origin != null) shown = origin
    val form = shown ?: return
    val scope = rememberCoroutineScope()
    val kept = rememberNewIssueForm(form, owner, writeScope) {
        val now = replica.state.value
        val start = startDraft(now.view, me, form.project, form.onMyIssues, dueDate = form.dueDate, status = form.status, filled = form.filled).withPicks(now.view, form.picks)
        NewIssueOpening(start, form.dueDate, me, now.view, now.base, form.picks, form.status, preview)
    }
    var draft by kept::draft
    var title by kept::title
    val editor = kept.editor
    val pending = kept.pending
    val extraLabels = kept.extraLabels
    // Restored from before it was created: there is nothing left to write.
    LaunchedEffect(kept) { if (kept.alreadyCreated) onDismiss() }
    // Each minute, and when the app comes back or the clock changes: the sheet shows the date that will be sent.
    val clock = rememberNow()
    LaunchedEffect(kept, clock) { kept.readAgain() }
    DisposableEffect(kept) {
        drafts.newIssue = owner to kept
        onDispose {}
    }
    // A kept repeat rule shows the days it gives from now on. One from words is read as they are.
    LaunchedEffect(kept) {
        val picked = kept.draft.repeat ?: return@LaunchedEffect
        val now = runCatching { preview(RecurrencePreviewBody(picked.text, picked.tz)) }.getOrNull() ?: return@LaunchedEffect
        kept.pickedRead(picked, now)
    }
    // What Create will send: picked in the Repeat picker, or set by words.
    val repeat = kept.repeating.repeat
    var open by rememberSaveable { mutableStateOf<DraftProperty?>(null) }
    var repeatOpen by rememberSaveable(form, stateSaver = REPEAT_OPEN_SAVER) { mutableStateOf(if (form.repeatFirst && kept.repeating.repeat == null && !kept.unread()) RepeatOpen(RepeatTarget.OfDraft) else null) }
    var titleFocused by remember(form) { mutableStateOf(false) }
    var pickerFocus by remember(form) { mutableStateOf(PickerFocusState<NewIssueFocus>()) }
    var busy by remember(form) { mutableStateOf(false) }
    var error by remember(form) { mutableStateOf<String?>(null) }
    var askingNote by rememberSaveable(form) { mutableStateOf(false) }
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
        askingNote = false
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

    fun delete(ids: List<String>) = ids.forEach { writeScope.launch { writes.removeFile(it) } }

    // The draft stays, however the sheet closes; a picture taken out of its text does not.
    fun release() {
        if (kept.isClosed) return
        open = null
        repeatOpen = null
        askingNote = false
        pickerFocus = PickerFocusState()
        delete(kept.close())
    }
    fun dismiss() {
        release()
        onDismiss()
    }
    DisposableEffect(form) { onDispose(::release) }
    LaunchedEffect(open, askingNote, titleFocused, editor.isFocused) {
        pickerFocus = onFocusSettled(pickerFocus, pickerOpen = open != null || askingNote, hasLiveFocus = titleFocused || editor.isFocused)
        if (open == null && !askingNote && pickerFocus.held != null) {
            delay(FOCUS_HOLD_FALLBACK_MS)
            pickerFocus = pickerFocus.copy(held = null)
        }
    }

    val offerDiscard = rememberDiscard(owner, drafts) { ids ->
        val pinned = writes.here()
        // One an issue has by now is not the draft's to delete.
        val attached = replica.state.value.view.files.filterValues { it.issueKey.isNotEmpty() }
        ids.filterNot { it in attached }.forEach { writeScope.launch { pinned.removeFile(it) } }
    }
    // A create that was not heard the end of may still turn out to have made it.
    LaunchedEffect(kept, state.base) {
        val made = kept.arrived(state.base) ?: return@LaunchedEffect
        // The prompt was asking for the create of that draft.
        if (askingNote) closePicker()
        toasts.show(alreadyMade(made))
    }
    fun discard() {
        val gone = kept.discard() ?: return
        open = null
        repeatOpen = null
        error = null
        val offer = offerDiscard(gone)
        toasts.show(
            DRAFT_DISCARDED,
            actionLabel = UNDO,
            onAction = offer::undo,
            key = DISCARDED_DRAFT,
            onGone = offer::end,
        )
    }

    // A kept file lives a day on the server, and one it no longer has refuses the whole create.
    suspend fun dropGoneFiles(): Boolean = kept.takeOff(writes.here().goneFiles(kept.pending.map { it.id }))
    LaunchedEffect(kept) { dropGoneFiles(); Unit }

    fun pictureInto(uri: Uri) {
        val into = kept.id
        editor.upload(
            writeScope, context, uri,
            send = { writes.uploadPendingFile(it.name, it.type, it.bytes) },
            onRefused = { error = it },
            onUploaded = { file ->
                if (kept.isClosed || kept.id != into) delete(listOf(file.id))
                else pending.add(PendingFile(file.id, inline = mediaKind(file) != null))
            },
        )
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) pictureInto(uri) }

    val refused = state.writeRefusedReason
    val ready = canCreate(title, uploading = editor.isUploading, busy = busy) && refused == null
    fun send(note: String?) {
        if (note == null && draft.copy(repeat = kept.repeating.repeat).asksWhatItWaitsFor()) {
            pickerFocus = onPickerOpened(pickerFocus, currentFocus(), pickerHasSearchField = true)
            askingNote = true
            return
        }
        busy = true
        error = null
        // What was discarded before this create does not come back over it.
        toasts.dismissKey(DISCARDED_DRAFT)
        val out = kept.sending(replica.state.value.base, replica.state.value.view)
        val text = editor.markdown.trim()
        val repeat = out.draft.repeat
        if (repeat != null) {
            val request = out.draft.toRecurrence(out.title, text)
            val sendKey = kept.keyFor(draft.project, request)
            writeScope.launch {
                when (val result = writes.createRecurrence(draft.project, request, sendKey)) {
                    is WriteResult.Ok -> {
                        kept.created()
                        // A recurring issue takes no files.
                        delete(pending.map { it.id })
                        release()
                        onRecurringCreated(result.value, firstDay(repeat.preview))
                    }
                    is WriteResult.Refused -> {
                        kept.refused(result.code)
                        error = notCreated("the recurring issue", result)
                        busy = false
                    }
                }
            }
            return
        }
        val sorted = sortPending(pending.toList(), text)
        val request = out.draft.toRequest(out.title, text, sorted.link, ZoneId.systemDefault(), note)
        val sendKey = kept.keyFor(request)
        writeScope.launch {
            when (val result = writes.createIssue(request, sendKey)) {
                is WriteResult.Ok -> {
                    kept.created()
                    release()
                    delete(sorted.discard)
                    onCreated(result.value.key)
                }
                is WriteResult.Refused -> {
                    kept.refused(result.code)
                    error = createError("the issue", result, fileGone = dropGoneFiles())
                    busy = false
                }
            }
        }
    }

    // As things stand now, after a wait.
    fun sendable() = canCreate(kept.title, uploading = editor.isUploading, busy = false) && replica.state.value.writeRefusedReason == null
    fun create(note: String? = null) {
        if (!ready || busy) return
        if (!kept.unread()) return send(note)
        // Words are about to set a repeat: the create waits for its rule, and a second press is nothing.
        busy = true
        scope.launch {
            val read = kept.readRule()
            busy = false
            if (read && sendable()) send(note)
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
                action = { ZkSendButton({ create() }, enabled = ready, label = if (repeat != null) CREATE_RECURRING else "Create") },
            )
        },
        footer = {
            Column {
                DueSaid(dueSaid(kept.due, kept.setWords, clock.toLocalDate()))
                DueSaid(repeatSaid(kept.repeating, kept.repeatWords))
                // The shell's toasts are under this sheet: it shows them itself, above its controls.
                ZkToastHost(toasts, bottomPadding = 8.dp, isOverlay = true)
                ZkWriteDisabledNote(refused)
                kept.note?.let { ZkText(it, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t2, maxLines = 4) }
                error?.let { ZkText(it, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t2, maxLines = 3) }
                if (editor.isUploading) {
                    ZkText(WAITING_FOR_UPLOADS, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3)
                }
                if (repeat != null) {
                    ZkText(EACH_PERIOD, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 2)
                }
                if (editor.trigger == null) {
                    if (kept.old) DiscardDraft(::discard)
                    ChipTray(
                        draft.copy(repeat = repeat), r, extraLabels.toList(), ::openPicker,
                        dueChips = { today -> DueChips(kept.due, today, { openPicker(DraftProperty.Due) }, kept::acceptDue, kept::refuseDue) },
                        repeatChips = {
                            val onOpen = { repeatOpen = RepeatOpen(RepeatTarget.OfDraft, repeat) }
                            RepeatChips(kept.repeating, onOpen, kept::acceptRepeat, kept::refuseRepeat)
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                val showEditorBar = editor.isFocused || pickerFocus.held is NewIssueFocus.Description
                EditorBar(editor, r, onPicture = { picker.launch(PICTURE_TYPES) }.takeIf { repeat == null }, toaster = toasts.asToaster(), visible = showEditorBar)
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
            if (repeat != null) {
                Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ZkIcon(ZkIcons.Repeat, tint = Zk.colors.t3, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    ZkText(NEW_RECURRING, style = Zk.type.secondary, color = Zk.colors.t3)
                }
            }
            val titleMark = kept.titleMark
            TitleField(
                title, { title = it }, titleFocus, onFocusChanged = { titleFocused = it }, onNext = editor::focusEnd,
                marks = listOfNotNull(titleMark?.let { DrawnMark(it.from until it.to, it.set) { kept.onWords(it) } }),
            )
            Spacer(Modifier.height(8.dp))
            val placed = kept.descriptionMarks
            val marks = remember(kept, placed) { placed.map { (mark, place) -> DueMark(place, mark.set) { kept.onWords(mark) } } }
            CompositionLocalProvider(LocalDueMarks provides marks) {
                RichEditor(editor, r, credentials, NO_LINKS, followLinks = false, placeholder = DESCRIPTION_PLACEHOLDER, onPicture = if (repeat == null) ::pictureInto else null)
            }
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
        due = kept.due.due,
        onPickDue = kept::pickDue,
    )
    WaitingNote(
        visible = askingNote,
        heading = NEW_IN_WAITING,
        action = CREATE_IN_WAITING,
        onDismiss = ::closePicker,
        onNote = {
            kept.waitingNote = it
            closePicker()
            create(it)
        },
        subject = kept.titleSent,
        initial = kept.waitingNote,
    )
    SavedWhileOpen(repeatOpen != null) {
        RepeatSheet(
            open = repeatOpen,
            replica = replica,
            writes = writes,
            preview = preview,
            writeScope = writeScope,
            toaster = toasts.asToaster(),
            onDismiss = { repeatOpen = null },
            onDraft = kept::pickRepeat,
        )
    }
}

private fun alreadyMade(made: Made): String =
    if (made.key == null) "This recurring issue was already created" else "${made.key} was already created"

/** The way to start clean, on a sheet that opened with a draft. */
@Composable
private fun DiscardDraft(onClick: () -> Unit) {
    ZkText(
        DISCARD_DRAFT,
        Modifier
            .padding(bottom = 4.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        style = Zk.type.secondary,
        color = Zk.colors.t3,
    )
}

@Composable
private fun TitleField(
    value: String,
    onChange: (String) -> Unit,
    focus: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onNext: () -> Unit,
    /** The words that set or offer the due date or the repeat, which a tap undoes or accepts. */
    marks: List<DrawnMark>,
) {
    val c = Zk.colors
    val layout = remember { TextLayoutHolder() }
    BasicTextField(
        value = value,
        onValueChange = { onChange(it.replace("\n", " ")) },
        modifier = Modifier.fillMaxWidth().undoPastKeyboard().focusRequester(focus).onFocusChanged { onFocusChanged(it.isFocused) }
            .dueTap(layout, marks),
        onTextLayout = { layout.layout = it },
        textStyle = Zk.type.title.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
        decorationBox = { inner ->
            Box(Modifier.dueWords({ layout.layout }, marks, c)) {
                if (value.isEmpty()) ZkText(TITLE_PLACEHOLDER, style = Zk.type.title, color = c.t4)
                inner()
            }
        },
    )
}

/** Status, assignee, epic, complexity and the labels, in Linear's tray above the keyboard. */
@Composable
private fun ChipTray(
    draft: NewIssueDraft,
    r: com.uesteibar.zirkular.replica.Replica,
    extra: List<String>,
    open: (DraftProperty) -> Unit,
    dueChips: @Composable (today: LocalDate) -> Unit,
    repeatChips: @Composable () -> Unit,
) {
    val assignee = draft.assignee?.let { r.members[it] }
    val epic = draft.epic?.let { r.epics[it] }
    val today = rememberToday()
    val repeat = draft.repeat
    ZkChipTray {
        if (repeat == null) {
            ZkChip(
                { open(DraftProperty.Status) },
                label = STATUS_LABEL.getValue(draft.status),
                leading = { StatusGlyph(IssueStatus.entries.first { it.wire == draft.status }, size = 16.dp) },
            )
        }
        ZkChip(
            { open(DraftProperty.Assignee) },
            label = assignee?.short ?: "Assignee",
            icon = ZkIcons.UserRound.takeIf { assignee == null },
            leading = assignee?.let { { ZkAvatar(it, size = 16.dp) } },
            placeholder = assignee == null,
        )
        val firstDue = repeat?.let { firstDay(it.preview) }
        if (firstDue != null) {
            // Each copy is due on its own period's day: this one shows the first, and cannot change.
            ZkChip(null, label = "Due ${dayTitle(LocalDate.parse(firstDue), today)}", icon = ZkIcons.Calendar)
        } else if (repeat == null) {
            dueChips(today)
        }
        repeatChips()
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
