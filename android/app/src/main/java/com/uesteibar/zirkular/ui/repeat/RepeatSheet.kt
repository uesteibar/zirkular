package com.uesteibar.zirkular.ui.repeat

import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.recurring.deleteRecurringIssue
import com.uesteibar.zirkular.ui.recurring.stoppedRepeatingMessage
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val TITLE = "Repeat"
private const val ZONE_TITLE = "Time zone"
private const val SET = "Set"
private const val CANCEL = "Cancel"
private const val READING = "Reading…"
private const val QUICK_FILLS = "Quick fills"
private const val TYPE_YOUR_OWN = "or type your own"
private const val THESE_WORK = "These work:"
private const val NEXT = "Next"
private const val REMOVE_REPEAT = "Remove repeat"
private const val OPEN_RECURRING = "Open recurring issue"
private const val STOP_REPEATING = "Stop repeating"
private const val NO_ZONE = "No zone matches"
private const val SEARCH_ZONES = "Search time zones"

/**
 * One opening of the Repeat sheet: what it sets and, for a draft, the rule it holds. Each opening is its own
 * instance, so the field starts afresh.
 */
@Serializable
class RepeatOpen(val target: RepeatTarget, val draft: RepeatDraft? = null)

/** Keeps the Repeat sheet open across process death; the sheet keeps what was typed in it. */
val REPEAT_OPEN_SAVER = Saver<RepeatOpen?, String>(
    save = { open -> open?.let { Json.encodeToString(RepeatOpen.serializer(), it) }.orEmpty() },
    restore = { saved -> saved.takeIf { it.isNotEmpty() }?.let { Json.decodeFromString(RepeatOpen.serializer(), it) } },
)

/** A row under the field that does something other than Set. */
private class Extra(val icon: ImageVector, val label: String, val run: () -> Unit)

/**
 * The Repeat sheet: one field read on the server once the typing pauses, what it read (the sentence, the zone and
 * the next periods) or why it could not, and Set. A draft only reports the rule through [onDraft]; an issue becomes
 * the first copy of a new recurring issue; a recurrence takes the new rule. Opened from a copy, it also offers the
 * recurring issue and Stop repeating.
 */
@Composable
fun RepeatSheet(
    open: RepeatOpen?,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    preview: suspend (RecurrencePreviewBody) -> RecurrencePreview,
    writeScope: CoroutineScope,
    toaster: Toaster,
    onDismiss: () -> Unit,
    onDraft: (RepeatDraft?) -> Unit = {},
    onOpenRecurrence: (projectId: String, id: String) -> Unit = { _, _ -> },
) {
    val state by replica.state.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(open) }
    if (open != null) shown = open
    val opening = shown ?: return
    val target = opening.target
    val view = state.view
    val issue = (target as? RepeatTarget.OfIssue)?.let { view.issues[it.key] }
    val rec = (target as? RepeatTarget.OfRecurrence)?.let { view.recurrences[it.id] }
    val gone = (target is RepeatTarget.OfIssue && issue == null) || (target is RepeatTarget.OfRecurrence && rec == null)
    val scope = rememberCoroutineScope()
    val previewer = remember(opening) { RepeatPreviewer(scope, preview) }
    val read by previewer.state.collectAsState()
    var zones by rememberSaveable(opening) { mutableStateOf(false) }
    var typed by rememberSaveable(opening) { mutableStateOf<String?>(null) }
    var typedZone by rememberSaveable(opening) { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }

    DisposableEffect(opening) {
        val start = typed?.let { it to typedZone } ?: opening.draft?.let { it.text to it.tz } ?: rec?.let { it.text to it.tz } ?: ("" to null)
        if (start.first.isNotEmpty()) previewer.type(start.first, start.second)
        onDispose { previewer.stop() }
    }
    // An issue or recurring issue deleted elsewhere takes its sheet with it.
    LaunchedEffect(gone, open) { if (gone && open != null) onDismiss() }
    LaunchedEffect(open) {
        if (open != null) runCatching { field.requestFocus() }
    }

    fun type(text: String, tz: String? = read.tz) {
        typed = text
        typedZone = tz
        previewer.type(text, tz)
    }

    fun set() {
        scope.launch {
            val now = previewer.now()
            val read = now.preview ?: return@launch
            if (!canSet(now)) return@launch
            val text = now.text.trim()
            onDismiss()
            when (target) {
                RepeatTarget.OfDraft -> onDraft(RepeatDraft(text, now.tz, read))
                is RepeatTarget.OfIssue -> {
                    val made = issue ?: return@launch
                    writeScope.launch {
                        val body = NewRecurrence(text = text, tz = now.tz, title = made.title, fromIssue = made.key)
                        when (val r = writes.createRecurrence(made.projectId, body)) {
                            is WriteResult.Ok -> toaster.show("${made.key} repeats · ${r.value.sentence}")
                            is WriteResult.Refused -> toaster.show(r.message)
                        }
                    }
                }
                is RepeatTarget.OfRecurrence -> {
                    val r = rec ?: return@launch
                    val patch = RecurrencePatch(text = text.takeIf { it != r.text }, tz = read.tz.takeIf { it != r.tz })
                    if (patch.text == null && patch.tz == null) return@launch
                    writeScope.launch {
                        val sent = writes.updateRecurrence(r.id, patch, read)
                        if (sent is WriteResult.Refused) toaster.show(sent.message)
                    }
                }
            }
        }
    }

    val extras = buildList {
        if (target == RepeatTarget.OfDraft && opening.draft != null) {
            add(Extra(ZkIcons.X, REMOVE_REPEAT) { onDismiss(); onDraft(null) })
        }
        if (target is RepeatTarget.OfRecurrence && target.copy != null && rec != null) {
            add(Extra(ZkIcons.ArrowUpRight, OPEN_RECURRING) { onDismiss(); onOpenRecurrence(rec.projectId, rec.id) })
            add(
                Extra(ZkIcons.X, STOP_REPEATING) {
                    onDismiss()
                    deleteRecurringIssue(writes, writeScope, toaster, rec.id, stoppedRepeatingMessage(rec.template.title))
                },
            )
        }
    }

    ZkSheet(
        visible = open != null,
        onDismiss = onDismiss,
        header = { ZkSheetHeader(onClose = onDismiss, center = { ZkText(TITLE, style = Zk.type.heading) }) },
        footer = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                ZkButton(CANCEL, onDismiss, kind = ZkButtonKind.Secondary)
                ZkButton(SET, ::set, enabled = canSet(read))
            }
        },
    ) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ZkDimens.page),
        ) {
            RuleField(read.text, ::type, field, onDone = ::set)
            Spacer(Modifier.height(12.dp))
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                val problem = read.problem
                val shownPreview = read.preview
                when {
                    read.text.isBlank() -> Presets(LocalDate.now()) { type(it); runCatching { field.requestFocus() } }
                    problem != null -> Problem(problem) { type(it); runCatching { field.requestFocus() } }
                    shownPreview != null -> Read(read.text, shownPreview, onZones = { zones = true })
                    else -> ZkText(READING, Modifier.padding(4.dp), style = Zk.type.secondary, color = Zk.colors.t3)
                }
            }
            if (extras.isNotEmpty()) {
                ZkDivider(Modifier.padding(vertical = 8.dp))
                extras.forEach { x -> SheetRow(x.icon, x.label, onClick = x.run) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    ZonePickerCard(
        visible = open != null && zones,
        current = read.preview?.tz ?: read.tz,
        onPick = { type(read.text, it) },
        onDismiss = { zones = false },
    )
}

/** The searchable list of time zones; picking one closes it. */
@Composable
fun ZonePickerCard(visible: Boolean, current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSheetQuery(visible)
    val matching = remember(query) { zonesMatching(query) }
    ZkPickerCard(
        visible = visible,
        title = ZONE_TITLE,
        onDismiss = onDismiss,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = SEARCH_ZONES,
    ) {
        if (matching.isEmpty()) item { ZkText(NO_ZONE, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = Zk.colors.t3) }
        items(matching.size) { i ->
            val z = matching[i]
            ZkPickerRow(z.replace('_', ' '), onClick = { onDismiss(); onPick(z) }, selected = z == current, icon = ZkIcons.Globe)
        }
    }
}

@Composable
private fun RuleField(value: String, onChange: (String) -> Unit, focus: FocusRequester, onDone: () -> Unit) {
    val c = Zk.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(16.dp)
    BasicTextField(
        value = value,
        onValueChange = { onChange(it.replace("\n", " ")) },
        modifier = Modifier.fillMaxWidth().undoPastKeyboard().focusRequester(focus).semantics { contentDescription = "Repeat rule" },
        singleLine = true,
        textStyle = Zk.type.body.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        interactionSource = interaction,
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .background(c.hover, shape)
                    .border(1.dp, if (focused) c.line2 else c.hover, shape)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkIcon(ZkIcons.Repeat, tint = c.t3, size = 18.dp)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) ZkText(REPEAT_PLACEHOLDER, color = c.t4, maxLines = 1)
                    inner()
                }
            }
        },
    )
}

@Composable
private fun Presets(today: LocalDate, onFill: (String) -> Unit) {
    val c = Zk.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkText(QUICK_FILLS, Modifier.weight(1f), style = Zk.type.secondary, color = c.t3)
        ZkText(TYPE_YOUR_OWN, style = Zk.type.secondary, color = c.t4)
    }
    repeatPresets(today).forEach { p -> SheetRow(ZkIcons.Repeat, p.label, note = p.text, mono = true, onClick = { onFill(p.text) }) }
}

@Composable
private fun Problem(problem: Teaching, onFill: (String) -> Unit) {
    val c = Zk.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        ZkIcon(ZkIcons.CircleAlert, Modifier.padding(top = 2.dp), tint = c.t1, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        ZkText(problem.headline, Modifier.weight(1f), style = Zk.type.bodyStrong, maxLines = 6)
    }
    if (problem.examples.isNotEmpty()) {
        ZkText(THESE_WORK, Modifier.padding(start = 32.dp, top = 2.dp, bottom = 6.dp), style = Zk.type.secondary, color = c.t3)
        problem.examples.forEach { x ->
            SheetRow(ZkIcons.CornerDownLeft, x.text, note = x.form.label, mono = true, monoLabel = true, onClick = { onFill(x.text) })
        }
    }
}

@Composable
private fun Read(text: String, preview: RecurrencePreview, onZones: () -> Unit) {
    val c = Zk.colors
    Column(Modifier.padding(horizontal = 4.dp)) {
        ZkText(preview.sentence, style = Zk.type.heading, maxLines = 3)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZkChip(
                onClick = onZones,
                modifier = Modifier.semantics { contentDescription = "Time zone: ${preview.tz}" },
                label = preview.tz.replace('_', ' '),
                icon = ZkIcons.Globe,
                trailingIcon = ZkIcons.ChevronDown,
            )
            Spacer(Modifier.weight(1f))
            ZkText("Read as ${formOf(text, preview.ruleKind).label}", style = Zk.type.secondary, color = c.t3)
        }
        val rows = nextRows(preview.next, preview.tz)
        if (rows.isNotEmpty()) {
            ZkText(NEXT, Modifier.padding(top = 18.dp, bottom = 4.dp), style = Zk.type.secondary, color = c.t3)
            rows.forEach { r ->
                Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    ZkText(r.weekday, Modifier.width(52.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)), color = c.t3)
                    ZkText(r.day, Modifier.weight(1f), color = c.t2)
                    ZkText(r.time, color = c.t3)
                }
            }
        }
    }
}

/** A row of the sheet: an icon, a label and a quiet note at the end. */
@Composable
private fun SheetRow(
    icon: ImageVector,
    label: String,
    note: String? = null,
    mono: Boolean = false,
    monoLabel: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.pickerRow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(icon, tint = c.t2, size = 18.dp)
        Spacer(Modifier.width(14.dp))
        ZkText(label, Modifier.weight(1f), style = if (monoLabel) Zk.type.mono.copy(fontSize = Zk.type.body.fontSize) else Zk.type.body, maxLines = 1)
        if (note != null) {
            Spacer(Modifier.width(10.dp))
            ZkText(note, style = if (mono && !monoLabel) Zk.type.mono else Zk.type.secondary, color = c.t3, maxLines = 1)
        }
    }
}
