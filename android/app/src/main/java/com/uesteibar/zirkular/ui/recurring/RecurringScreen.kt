package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.ui.components.SavedWhileOpen
import com.uesteibar.zirkular.ui.repeat.REPEAT_OPEN_SAVER
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.api.RecurrenceCopy
import com.uesteibar.zirkular.api.RecurrenceDetail
import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.RecurrenceRead
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.issue.EditableTitle
import com.uesteibar.zirkular.ui.issue.RETRY
import com.uesteibar.zirkular.ui.issue.SAVE_FAILED
import com.uesteibar.zirkular.ui.issue.AlsoEdited
import com.uesteibar.zirkular.ui.issue.TitleEditor
import com.uesteibar.zirkular.ui.issue.rememberDescriptionEditor
import com.uesteibar.zirkular.ui.issue.rememberTextField
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.codeCopier
import com.uesteibar.zirkular.ui.newissue.DraftPickers
import com.uesteibar.zirkular.ui.newissue.DraftProperty
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.repeat.RepeatOpen
import com.uesteibar.zirkular.ui.repeat.RepeatSheet
import com.uesteibar.zirkular.ui.repeat.RepeatTarget
import com.uesteibar.zirkular.ui.repeat.ZonePickerCard
import com.uesteibar.zirkular.ui.repeat.nextRows
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.text.DraftKey
import com.uesteibar.zirkular.text.TextDrafts
import com.uesteibar.zirkular.text.TextPart
import com.uesteibar.zirkular.text.TextTarget
import com.uesteibar.zirkular.ui.markdown.Markdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

const val PAUSED_NOTE = "Paused. Periods are skipped until you resume; open copies stay."
const val EACH_COPY_NOTE = "Each copy starts in Todo, due on its day."
private const val KICKER = "Recurring issue · makes a new copy each period"
private const val UPCOMING = "Upcoming"
private const val COPIES = "Copies"
private const val PAUSED_NONE = "Paused: no copies are made."
private const val ENDED_NONE = "The rule has ended: no more copies."
private const val NOTHING_NONE = "Nothing in the next year."
private const val NO_COPIES = "No copies yet."
private const val RESUME = "Resume"
private const val DESCRIPTION_PLACEHOLDER = "Add a description for each copy…"
private const val NOT_FOUND = "Recurring issue not found"
private const val NOT_FOUND_NOTE = "It may have been deleted."
private const val LABEL = "Label"


/** The head of the Upcoming list: how many periods wait, then the next few, in the rule's zone; nothing while paused. */
fun upcomingHead(rec: Recurrence, read: RecurrenceRead?): String {
    if (rec.paused) return ""
    val queued = read?.queued ?: 0
    return "${if (queued > 0) "$queued queued, then " else ""}next $UPCOMING_FUTURE · ${rec.tz}"
}

/** Why queued periods wait: the open copy has to close first. */
fun queueNote(openCopy: String) =
    "$openCopy is still open. Periods that pass before it closes wait here, and each becomes a copy as soon as the previous one closes."

/**
 * A recurring issue on its own page (`project/{id}/recurring/{recurrenceId}`), the twin of an issue's page: the
 * template every copy starts from, edited in place, the rule, what comes next and what it made. The web's
 * `RecurrencePage`. What the server derives (the next period, the queue, the copies) is read again whenever the
 * recurrence or one of its copies changes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecurringScreen(
    projectId: String,
    id: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    reads: RecurrenceReads,
    toaster: Toaster,
    writeScope: CoroutineScope,
    drafts: TextDrafts,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val r = state.view
    val rec = r.recurrences[id]?.takeIf { it.projectId == projectId }
    val canWrite = state.writeRefusedReason == null
    var leaving by remember(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    fun patch(p: RecurrencePatch) {
        writeScope.launch {
            val res = writes.updateRecurrence(id, p)
            if (res is WriteResult.Refused) toaster.show(res.message)
        }
    }

    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = ZkDimens.page, vertical = 8.dp).height(ZkDimens.control),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
                Spacer(Modifier.weight(1f))
                if (rec != null && canWrite) {
                    Box {
                        ZkIconButton(ZkIcons.Ellipsis, "More", { menu = true })
                        RecurrenceMenu(
                            expanded = menu,
                            onDismiss = { menu = false },
                            paused = rec.paused,
                            onPaused = { setRecurringPaused(writes, writeScope, toaster, id, it) },
                            onDelete = {
                                leaving = true
                                deleteRecurringIssue(writes, writeScope, toaster, id)
                                onBack()
                            },
                        )
                    }
                }
            }
            if (rec == null) {
                if (!leaving) ZkEmptyState(ZkIcons.Repeat, NOT_FOUND, message = NOT_FOUND_NOTE)
            } else {
                RecurringBody(rec, r, state.key, drafts, replica, writes, reads, toaster, writeScope, canWrite, state.pageWriteNote, ::patch, onOpenIssue, leaving)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecurringBody(
    rec: Recurrence,
    r: Replica,
    replicaKey: ReplicaKey?,
    drafts: TextDrafts,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    reads: RecurrenceReads,
    toaster: Toaster,
    writeScope: CoroutineScope,
    canWrite: Boolean,
    pageNote: String?,
    patch: (RecurrencePatch) -> Unit,
    onOpenIssue: (String) -> Unit,
    leaving: Boolean,
) {
    val c = Zk.colors
    val id = rec.id
    val today = LocalDate.now()
    val stamp = readsStamp(r, setOf(id))
    val detail by produceState<RecurrenceDetail?>(null, id, stamp) {
        value = runCatching { reads.detail(id) }.getOrNull() ?: value
    }
    val read = detail?.recurrence
    val upcoming by produceState<List<Occurrence>?>(null, id, rec.updatedAt, rec.tz, read?.nextAt, read?.queued, today) {
        val known = read ?: return@produceState
        value = runCatching { loadUpcoming(rec, known.progress(), today) { from, to -> reads.occurrences(from, to, rec.projectId) } }.getOrNull()
    }
    val onFailure: (String, () -> Unit) -> Unit = { field, retry -> toaster.showAction(SAVE_FAILED, RETRY, field, retry) }
    fun draftKey(part: TextPart) = DraftKey(replicaKey ?: ReplicaKey("", ""), TextTarget.Recurrence, id, part)
    val titleField = rememberTextField(drafts, draftKey(TextPart.Title), rec.template.title, null, onFailure)
    val title = remember(titleField) { TitleEditor(titleField) }
    val uri = LocalUriHandler.current
    // The description follows no chips here, so a link's address is all it asks of these.
    val context = LocalContext.current
    val descriptionLinks = remember(uri, context, toaster) {
        MarkdownLinks({}, {}, {}, { runCatching { uri.openUri(it) } }, {}, codeCopier(context) { toaster.show(it) })
    }
    val descriptionField = rememberTextField(drafts, draftKey(TextPart.Description), rec.template.description, null, onFailure)
    val description = rememberDescriptionEditor(descriptionField)
    var property by remember(id) { mutableStateOf<DraftProperty?>(null) }
    var zones by rememberSaveable(id) { mutableStateOf(false) }
    var repeat by rememberSaveable(id, stateSaver = REPEAT_OPEN_SAVER) { mutableStateOf<RepeatOpen?>(null) }
    val newLabels = remember(id) { mutableStateListOf<String>() }
    // Closing the keyboard leaves the field, as on the issue page.
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var wasImeVisible by remember(id) { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        val sheetOpen = property != null || zones || repeat != null
        if (wasImeVisible && !imeVisible && !sheetOpen && (title.isFocused || description.isFocused)) focusManager.clearFocus()
        wasImeVisible = imeVisible
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            if (rec.paused) PausedBanner(enabled = canWrite) { setRecurringPaused(writes, writeScope, toaster, id, false) }
            ZkWriteDisabledNote(pageNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp))
            Column(Modifier.padding(horizontal = ZkDimens.page).padding(top = 4.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZkIcon(ZkIcons.Repeat, tint = c.t3, size = 14.dp)
                    Spacer(Modifier.width(6.dp))
                    ZkText(KICKER, style = Zk.type.secondary, color = c.t3)
                }
                Spacer(Modifier.height(6.dp))
                if (canWrite || titleField.focused || titleField.unsaved != null) {
                    EditableTitle(title, onNext = description::focusEnd)
                } else {
                    ZkText(titleField.shown, style = Zk.type.title, maxLines = 6)
                }
                AlsoEdited(titleField, r.members) { ZkText(it, style = Zk.type.heading) }
            }
            TemplateChips(rec, r, canWrite, onRepeat = { repeat = RepeatOpen(RepeatTarget.OfRecurrence(id)) }, onZones = { zones = true }, onOpen = { property = it })
            ZkText(EACH_COPY_NOTE, Modifier.padding(horizontal = ZkDimens.page, vertical = 8.dp), style = Zk.type.caption, color = c.t3, maxLines = 2)
            RichEditor(
                description,
                r,
                replica.activeSession()?.credentials,
                descriptionLinks,
                followLinks = false,
                openUrls = true,
                modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 12.dp),
                placeholder = DESCRIPTION_PLACEHOLDER,
            )
            AlsoEdited(descriptionField, r.members, Modifier.padding(horizontal = ZkDimens.page)) {
                Markdown(it, r, replica.activeSession()?.credentials, descriptionLinks)
            }
            ZkDivider(Modifier.padding(horizontal = ZkDimens.page, vertical = 12.dp))
            Upcoming(rec, read, upcoming, today)
            ZkDivider(Modifier.padding(horizontal = ZkDimens.page, vertical = 12.dp))
            Copies(detail?.copies, today, onOpenIssue)
            PillClearance()
        }
        EditorBar(description, r, onPicture = null, toaster = toaster, modifier = Modifier.align(Alignment.BottomCenter))
    }

    SavedWhileOpen(repeat != null) {
        RepeatSheet(
            open = repeat.takeIf { !leaving },
            replica = replica,
            writes = writes,
            preview = reads::preview,
            writeScope = writeScope,
            toaster = toaster,
            onDismiss = { repeat = null },
        )
    }
    ZonePickerCard(visible = zones && !leaving, current = rec.tz, onPick = { patch(RecurrencePatch(tz = it)) }, onDismiss = { zones = false })
    val draft = rec.asDraft()
    DraftPickers(
        open = property.takeIf { !leaving },
        draft = draft,
        r = r,
        me = replica.activeSession()?.member?.id.orEmpty(),
        labels = (r.labels + newLabels).distinct(),
        onDraft = { d -> templatePatch(rec.template, d)?.let(patch) },
        onNewLabel = { name ->
            newLabels.add(name)
            templatePatch(rec.template, draft.withLabelToggled(name))?.let(patch)
        },
        onDismiss = { property = null },
    )
}

@Composable
private fun PausedBanner(enabled: Boolean, onResume: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.wash)
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(ZkIcons.Pause, tint = c.t2, size = 16.dp)
        Spacer(Modifier.width(10.dp))
        ZkText(PAUSED_NOTE, Modifier.weight(1f), style = Zk.type.secondary, color = c.t2, maxLines = 3)
        Spacer(Modifier.width(8.dp))
        ZkButton(RESUME, onResume, kind = ZkButtonKind.Secondary, icon = ZkIcons.Play, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateChips(
    rec: Recurrence,
    r: Replica,
    enabled: Boolean,
    onRepeat: () -> Unit,
    onZones: () -> Unit,
    onOpen: (DraftProperty) -> Unit,
) {
    val c = Zk.colors
    val t = rec.template
    val assignee = t.assigneeId?.let { r.members[it] }
    val epic = t.epicId?.let { r.epics[it] }
    Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.wash).padding(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ZkChip(onRepeat, label = rec.sentence, icon = ZkIcons.Repeat, enabled = enabled)
            ZkChip(onZones, label = rec.tz.replace('_', ' '), icon = ZkIcons.Globe, enabled = enabled)
            ZkChip(
                { onOpen(DraftProperty.Assignee) },
                label = assignee?.short ?: "Assignee",
                placeholder = assignee == null,
                icon = if (assignee == null) ZkIcons.UserRound else null,
                leading = assignee?.let { { ZkAvatar(it, size = 18.dp) } },
                enabled = enabled,
            )
            ZkChip({ onOpen(DraftProperty.Epic) }, label = epic?.name ?: "Epic", placeholder = epic == null, icon = ZkIcons.Layers, enabled = enabled)
            ZkChip(
                { onOpen(DraftProperty.Complexity) },
                label = t.complexity?.let { COMPLEXITY_LABEL[it] ?: it } ?: "Complexity",
                placeholder = t.complexity == null,
                icon = ZkIcons.Gauge,
                enabled = enabled,
            )
            t.labels.forEach { label ->
                ZkChip({ onOpen(DraftProperty.Labels) }, label = label, leading = { LabelDot() }, enabled = enabled)
            }
            ZkChip({ onOpen(DraftProperty.Labels) }, label = LABEL, placeholder = true, icon = ZkIcons.Plus, enabled = enabled)
        }
    }
}

@Composable
private fun LabelDot() {
    Box(Modifier.size(8.dp).clip(CircleShape).background(Zk.colors.t3))
}

@Composable
private fun SectionHead(title: String, note: String) {
    Row(Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkText(title, Modifier.semantics { heading() }, style = Zk.type.bodyStrong)
        if (note.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            ZkText(note, Modifier.weight(1f, fill = false), style = Zk.type.secondary, color = Zk.colors.t3)
        }
    }
}

@Composable
private fun NoneLine(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Row(Modifier.padding(horizontal = ZkDimens.page, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            ZkIcon(icon, tint = Zk.colors.t3, size = 14.dp)
            Spacer(Modifier.width(8.dp))
        }
        ZkText(text, style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 2)
    }
}

/** The periods not made yet: the queued ones, then the next few, as Daily will show them. */
@Composable
private fun Upcoming(rec: Recurrence, read: RecurrenceRead?, found: List<Occurrence>?, today: LocalDate) {
    val c = Zk.colors
    SectionHead(UPCOMING, upcomingHead(rec, read))
    val open = read?.openCopy
    if (!rec.paused && open != null && read.queued > 0) {
        ZkText(queueNote(open), Modifier.padding(horizontal = ZkDimens.page, vertical = 4.dp), style = Zk.type.secondary, color = c.t3, maxLines = 4)
    }
    when {
        rec.paused -> NoneLine(PAUSED_NONE, ZkIcons.Pause)
        found == null -> Unit
        found.isEmpty() -> NoneLine(if (read?.ended == true) ENDED_NONE else NOTHING_NONE)
        else -> found.forEach { o ->
            val time = nextRows(listOf(o.at), rec.tz).first().time
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = ZkDimens.page),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusGlyph(IssueStatus.Todo, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                ZkText("${dayTitle(LocalDate.parse(o.day), today)}, $time", Modifier.weight(1f), color = if (o.queued) c.t1 else c.t2)
                ZkText(upcomingTag(o, today), style = Zk.type.secondary, color = if (o.queued) c.t1 else c.t3)
            }
        }
    }
}

/** What it has made, newest first; a row opens the copy. */
@Composable
private fun Copies(copies: List<RecurrenceCopy>?, today: LocalDate, onOpenIssue: (String) -> Unit) {
    val c = Zk.colors
    SectionHead(COPIES, copies?.size?.toString().orEmpty())
    when {
        copies == null -> Unit
        copies.isEmpty() -> NoneLine(NO_COPIES)
        else -> copies.forEach { copy ->
            val status = IssueStatus.entries.firstOrNull { it.wire == copy.status } ?: IssueStatus.Todo
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(role = Role.Button) { onOpenIssue(copy.key) }
                    .padding(horizontal = ZkDimens.page),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusGlyph(status, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                ZkText(copy.key, style = Zk.type.secondary, color = c.t3)
                Spacer(Modifier.width(10.dp))
                ZkText(copy.title, Modifier.weight(1f))
                copy.dueDate?.let {
                    Spacer(Modifier.width(8.dp))
                    ZkText("Due ${dayTitle(LocalDate.parse(it), today)}", style = Zk.type.secondary, color = c.t3)
                }
            }
        }
    }
}
