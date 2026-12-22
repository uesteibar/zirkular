package com.uesteibar.zirkular.ui.pickers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.COMPLEXITIES
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.COMPLEXITY_MEANING
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.WAITING_QUESTION
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.assignablePeople
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.monthGrid
import com.uesteibar.zirkular.replica.monthTitle
import com.uesteibar.zirkular.replica.openOn
import com.uesteibar.zirkular.replica.parentOf
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.daily.rememberToday
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate

/** The properties of an issue that have a picker. */
enum class Property {
    Status, Assignee, Epic, Labels, Due, Complexity, Parent;

    /** Whether this picker shows a search field (pickers without one must never take focus). */
    val hasSearchField: Boolean get() = this != Complexity
}

private const val NOTE_LIMIT = 500
private const val PARENT_ROWS_MAX = 60

private fun wire(status: String): IssueStatus = IssueStatus.entries.first { it.wire == status }

/**
 * The picker for [open] on issue [key], as one Linear-style card; nothing when [open] is null. It knows no page:
 * the issue page and a list's context menu both hold the [open] state and a [PropertyActions].
 * [writeRefusedReason] (offline) keeps the rows from sending and says why at the top.
 */
@Composable
fun PropertyPickers(
    open: Property?,
    key: String,
    replica: Replica,
    me: String,
    writeRefusedReason: String?,
    actions: PropertyActions,
    onDismiss: () -> Unit,
) {
    val issue = replica.issues[key] ?: return
    var step by remember(key) { mutableStateOf<StatusStep?>(null) }
    var target by remember(key) { mutableStateOf<String?>(null) }
    val can = writeRefusedReason == null

    fun pickStatus(to: String) {
        if (!can) return
        when (val next = statusStep(replica, issue, me, to)) {
            StatusStep.Send -> {
                actions.setStatus(key, to)
                onDismiss()
            }
            else -> {
                target = to
                step = next
                onDismiss()
            }
        }
    }

    StatusPicker(open == Property.Status, issue, replica, me, writeRefusedReason, ::pickStatus, onDismiss)
    AssigneePicker(open == Property.Assignee, issue, replica, writeRefusedReason, { if (can) actions.setAssignee(key, it) }, onDismiss)
    EpicPicker(
        open == Property.Epic, issue, replica, writeRefusedReason,
        pick = { if (can) actions.setEpic(key, it) },
        create = { if (can) actions.createEpicAndSet(key, issue.projectId, it) },
        onDismiss = onDismiss,
    )
    LabelPicker(
        open == Property.Labels, issue, replica, writeRefusedReason,
        toggle = { if (can) actions.setLabels(key, toggled(issue.labels, it)) },
        create = { if (can) actions.createLabelAndAdd(key, issue.labels, it) },
        onDismiss = onDismiss,
    )
    DuePicker(open == Property.Due, issue, writeRefusedReason, { if (can) actions.setDue(key, it) }, onDismiss)
    ComplexityPicker(open == Property.Complexity, issue, writeRefusedReason, { if (can) actions.setComplexity(key, it) }, onDismiss)
    ParentPicker(open == Property.Parent, issue, replica, writeRefusedReason, { if (can) actions.setParent(key, it, parentOf(replica, key)) }, onDismiss)

    val to = target
    val asked = step
    WaitingNote(
        visible = asked == StatusStep.AskNote && to != null,
        key = key,
        onDismiss = { step = null },
        onMove = { note ->
            if (to != null) actions.setStatus(key, to, note = note)
            step = null
        },
    )
    val close = asked as? StatusStep.AskClose
    val result = if (to == "canceled") "Canceled" else "Done"
    ZkConfirmSheet(
        visible = close != null && to != null,
        title = "Mark $key $result?",
        message = close?.let { closeSentence(issue.title, it, replica) },
        confirmLabel = "Mark $result",
        dismissLabel = "Keep open",
        onConfirm = {
            if (to != null && close != null) actions.setStatus(key, to, closeSubIssues = true, stayNote = stayClause(close, replica))
            step = null
        },
        onDismiss = { step = null },
    )
}

private fun count(n: Int) = "$n sub-issue${if (n == 1) "" else "s"}"

private fun agentsOf(stay: List<Issue>, r: Replica): String =
    stay.map { r.members[it.assigneeId]?.short ?: "an agent" }.distinct().joinToString(" and ")

private fun stayClause(plan: StatusStep.AskClose, r: Replica): String? =
    if (plan.stay.isEmpty()) null else "${plan.stay.size} assigned to ${agentsOf(plan.stay, r)} stay${if (plan.stay.size == 1) "s" else ""} open"

/** The sentence of the confirm: what closes, and what an agent keeps open. */
private fun closeSentence(title: String, plan: StatusStep.AskClose, r: Replica): String {
    val body = when {
        plan.stay.isEmpty() -> {
            val n = plan.close.size
            "${count(n)} ${if (n == 1) "is" else "are"} still open. ${if (n == 1) "It" else "They"} will close too."
        }
        plan.close.isEmpty() -> {
            val n = plan.stay.size
            "${count(n)} ${if (n == 1) "is" else "are"} still open, assigned to ${agentsOf(plan.stay, r)}. ${if (n == 1) "It stays" else "They stay"} open."
        }
        else -> "${plan.close.size} will close. ${stayClause(plan, r)}."
    }
    return "$title has open sub-issues. $body You can undo it."
}

// --- status ------------------------------------------------------------------------------------

@Composable
private fun StatusPicker(
    visible: Boolean,
    issue: Issue,
    r: Replica,
    me: String,
    refused: String?,
    pick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(visible) { mutableStateOf("") }
    val options = statusOptions(r, issue, me).filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
    ZkPickerCard(visible, "Status", onDismiss, query, { query = it }, searchPlaceholder = "Change status…") {
        pickerNotes(refused, ownershipNote(r, issue, me))
        items(options.size, key = { options[it].status }) { i ->
            val o = options[i]
            ZkPickerRow(
                o.label,
                onClick = { if (o.refusal == null) pick(o.status) },
                modifier = if (o.refusal != null) Modifier.alpha(DISABLED_ALPHA) else Modifier,
                selected = o.selected,
                leading = { StatusGlyph(wire(o.status), size = 18.dp) },
            )
        }
    }
}

private const val DISABLED_ALPHA = 0.4f

private fun LazyListScope.pickerNotes(refused: String?, note: String? = null) {
    if (refused != null) item("refused") { ZkWriteDisabledNote(refused, Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
    if (note != null) {
        item("note") { ZkText(note, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 3) }
    }
}

/** The Waiting move asks what is waited for, and from whom: the note is required (law 22). */
@Composable
private fun WaitingNote(visible: Boolean, key: String, onDismiss: () -> Unit, onMove: (String) -> Unit) {
    var note by remember(visible) { mutableStateOf("") }
    ZkPickerCard(
        visible, "Move $key to Waiting", onDismiss, note, { note = it.take(NOTE_LIMIT) },
        searchPlaceholder = "The staging deploy, from ops",
    ) {
        item("question") { ZkText(WAITING_QUESTION, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 2) }
        item("move") {
            ZkPickerRow(
                "Move to Waiting",
                onClick = { if (note.isNotBlank()) onMove(note.trim()) },
                modifier = if (note.isBlank()) Modifier.alpha(DISABLED_ALPHA) else Modifier,
                icon = ZkIcons.Check,
            )
        }
    }
}

// --- assignee ----------------------------------------------------------------------------------

@Composable
private fun AssigneePicker(visible: Boolean, issue: Issue, r: Replica, refused: String?, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by remember(visible) { mutableStateOf("") }
    val people = assignablePeople(r, issue.projectId)
        ?: (activeMembers(r, HUMAN) + activeMembers(r, Member.KIND_AGENT))
    val match = people.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val humans = match.filter { !it.isAgent }
    val agents = match.filter { it.isAgent }
    ZkPickerCard(visible, "Assignee", onDismiss, query, { query = it }, searchPlaceholder = "Assign to…") {
        pickerNotes(refused)
        if (query.isBlank()) {
            item("none") {
                ZkPickerRow("No assignee", { pick(null); onDismiss() }, selected = issue.assigneeId.isNullOrEmpty(), icon = ZkIcons.UserRound)
            }
        }
        memberGroup("People", humans, issue, pick, onDismiss)
        memberGroup("Agents", agents, issue, pick, onDismiss)
    }
}

private const val HUMAN = "human"

private fun LazyListScope.memberGroup(title: String, members: List<Member>, issue: Issue, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    if (members.isEmpty()) return
    item("h-$title") { ZkSectionHeader(title) }
    items(members.size, key = { members[it].id }) { i ->
        val m = members[i]
        ZkPickerRow(
            m.name,
            onClick = { pick(m.id); onDismiss() },
            selected = issue.assigneeId == m.id,
            leading = { ZkAvatar(m, size = 22.dp) },
        )
    }
}

// --- epic --------------------------------------------------------------------------------------

@Composable
private fun EpicPicker(
    visible: Boolean,
    issue: Issue,
    r: Replica,
    refused: String?,
    pick: (String?) -> Unit,
    create: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(visible) { mutableStateOf("") }
    val epics = projectEpics(r, issue.projectId).filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val fresh = query.trim().takeIf { t -> t.isNotEmpty() && epics.none { it.name.equals(t, ignoreCase = true) } }
    ZkPickerCard(visible, "Epic", onDismiss, query, { query = it }, searchPlaceholder = "Set epic…") {
        pickerNotes(refused)
        if (query.isBlank()) {
            item("none") { ZkPickerRow("No epic", { pick(null); onDismiss() }, selected = issue.epicId.isNullOrEmpty(), icon = ZkIcons.Layers) }
        }
        items(epics.size, key = { epics[it].id }) { i ->
            val e = epics[i]
            ZkPickerRow(e.name, { pick(e.id); onDismiss() }, selected = issue.epicId == e.id, icon = ZkIcons.Layers)
        }
        if (fresh != null) item("create") { ZkPickerRow("Create epic “$fresh”", { create(fresh); onDismiss() }, icon = ZkIcons.Plus) }
    }
}

// --- labels ------------------------------------------------------------------------------------

@Composable
private fun LabelPicker(
    visible: Boolean,
    issue: Issue,
    r: Replica,
    refused: String?,
    toggle: (String) -> Unit,
    create: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(visible) { mutableStateOf("") }
    val all = (r.labels + issue.labels).distinct()
    val shown = all.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }
    val fresh = newLabelName(all, query)
    ZkPickerCard(visible, "Labels", onDismiss, query, { query = it }, searchPlaceholder = "Add labels…") {
        pickerNotes(refused)
        items(shown.size, key = { shown[it] }) { i ->
            val label = shown[i]
            ZkPickerRow(label, { toggle(label) }, selected = label in issue.labels, leading = { LabelDot() })
        }
        if (fresh != null) item("create") { ZkPickerRow("Create label “$fresh”", { create(fresh); query = "" }, icon = ZkIcons.Plus) }
    }
}

@Composable
private fun LabelDot() {
    Box(Modifier.size(10.dp).border(BorderStroke(1.5.dp, Zk.colors.t3), CircleShape))
}

// --- due date ----------------------------------------------------------------------------------

private val WEEKDAYS = listOf("M", "T", "W", "T", "F", "S", "S")
private const val MONTHS_IN_YEAR = 12

@Composable
private fun DuePicker(visible: Boolean, issue: Issue, refused: String?, pick: (Due?) -> Unit, onDismiss: () -> Unit) {
    DueDatePickerCard(
        visible = visible,
        due = dueOf(issue, rememberNow().zone),
        refused = refused,
        onPick = pick,
        onDismiss = onDismiss,
    )
}

/**
 * Reusable Linear-style due-date picker card shared by [PropertyPickers], the Daily date sheet
 * ("Pick date…"), and [com.uesteibar.zirkular.ui.newissue.DraftPickers].
 */
@Composable
fun DueDatePickerCard(
    visible: Boolean,
    due: Due?,
    onPick: (Due?) -> Unit,
    onDismiss: () -> Unit,
    refused: String? = null,
) {
    val today = rememberToday()
    val currentDueDate = due?.day
    fun pick(day: String) {
        onPick(Due(day, due?.time))
        onDismiss()
    }
    var query by remember(visible) { mutableStateOf("") }
    val start = openOn(currentDueDate, today)
    var year by remember(visible) { mutableStateOf(start.first) }
    var month by remember(visible) { mutableStateOf(start.second) }
    val typed = query.trim().takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val c = Zk.colors
    ZkPickerCard(visible, "Due date", onDismiss, query, { query = it }, searchPlaceholder = "Type a date, 2026-12-20", autoFocus = false) {
        pickerNotes(refused)
        if (typed != null) item("typed") { ZkPickerRow("Set to ${dueLabel(typed, today)}", { pick(typed) }, icon = ZkIcons.Calendar) }
        item("month") {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ZkText(monthTitle(year, month), Modifier.weight(1f), style = Zk.type.bodyStrong)
                ZkIconButton(ZkIcons.ChevronLeft, "Previous month", {
                    if (month == 1) { month = MONTHS_IN_YEAR; year -= 1 } else month -= 1
                }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp)
                ZkIconButton(ZkIcons.ChevronRight, "Next month", {
                    if (month == MONTHS_IN_YEAR) { month = 1; year += 1 } else month += 1
                }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp)
            }
        }
        item("weekdays") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                WEEKDAYS.forEach { ZkText(it, Modifier.weight(1f), style = Zk.type.caption, color = c.t4, align = TextAlign.Center) }
            }
        }
        val weeks = monthGrid(year, month)
        items(weeks.size, key = { "w-$year-$month-$it" }) { w ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                weeks[w].forEach { day ->
                    Box(Modifier.weight(1f).height(44.dp), contentAlignment = Alignment.Center) {
                        if (day != null) DayCell(day, selected = day == currentDueDate, today = day == isoDay(today)) { pick(day) }
                    }
                }
            }
        }
        if (!currentDueDate.isNullOrEmpty()) {
            item("clear") { ZkPickerRow("No due date", { onPick(null); onDismiss() }, icon = ZkIcons.X) }
        }
    }
}

@Composable
private fun DayCell(day: String, selected: Boolean, today: Boolean, onClick: () -> Unit) {
    val c = Zk.colors
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(c.ink) else if (today) Modifier.border(1.dp, c.line2, CircleShape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ZkText(
            day.takeLast(2).trimStart('0'),
            style = if (today) Zk.type.body.copy(fontWeight = FontWeight.SemiBold) else Zk.type.body,
            color = if (selected) c.onInk else c.t1,
            align = TextAlign.Center,
        )
    }
}

// --- complexity --------------------------------------------------------------------------------

@Composable
private fun ComplexityPicker(visible: Boolean, issue: Issue, refused: String?, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    ZkPickerCard(visible, "Complexity", onDismiss, query = "", onQueryChange = {}, autoFocus = false, searchable = false) {
        pickerNotes(refused)
        item("none") { ZkPickerRow("No complexity", { pick(null); onDismiss() }, selected = issue.complexity.isNullOrEmpty(), icon = ZkIcons.Gauge) }
        items(COMPLEXITIES.size, key = { COMPLEXITIES[it] }) { i ->
            val value = COMPLEXITIES[i]
            NotedPickerRow(COMPLEXITY_LABEL.getValue(value), COMPLEXITY_MEANING.getValue(value), issue.complexity == value) { pick(value); onDismiss() }
        }
    }
}

/** A picker row with a quiet line under its label. */
@Composable
private fun NotedPickerRow(label: String, note: String, selected: Boolean, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .height(ZkDimens.pickerRow)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.uesteibar.zirkular.ui.icons.ZkIcon(ZkIcons.Gauge, tint = c.t2)
        androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            ZkText(label)
            ZkText(note, style = Zk.type.caption, color = c.t3)
        }
        if (selected) com.uesteibar.zirkular.ui.icons.ZkIcon(ZkIcons.Check, tint = c.t1, size = 18.dp)
    }
}

// --- parent ------------------------------------------------------------------------------------

@Composable
private fun ParentPicker(visible: Boolean, issue: Issue, r: Replica, refused: String?, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by remember(visible) { mutableStateOf("") }
    val options = parentOptions(r, issue.key, query)
    val c = Zk.colors
    ZkPickerCard(visible, "Make sub-issue of", onDismiss, query, { query = it }, searchPlaceholder = "Key or title") {
        pickerNotes(refused)
        if (parentOf(r, issue.key) != null && query.isBlank()) {
            item("none") { ZkPickerRow("No parent", { pick(null); onDismiss() }, icon = ZkIcons.X) }
        }
        items(options.size.coerceAtMost(PARENT_ROWS_MAX), key = { options[it].issue.key }) { i ->
            val o = options[i]
            Row(
                Modifier.fillMaxWidth().then(if (o.problem != null) Modifier.alpha(DISABLED_ALPHA) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkPickerRow(
                    "${o.issue.key} ${o.issue.title}",
                    onClick = { if (o.problem == null) { pick(if (o.current) null else o.issue.key); onDismiss() } },
                    modifier = Modifier.weight(1f),
                    selected = o.current,
                    leading = { StatusGlyph(wire(o.issue.status), size = 18.dp) },
                )
                if (o.problem != null) ZkText(o.problem.note, Modifier.padding(end = 20.dp), style = Zk.type.caption, color = c.t3)
            }
        }
    }
}
