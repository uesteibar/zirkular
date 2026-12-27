package com.uesteibar.zirkular.ui.newissue

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.COMPLEXITIES
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.assignablePeople
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.connectAgentRow
import com.uesteibar.zirkular.ui.pickers.rememberConnectAgent
import com.uesteibar.zirkular.ui.pickers.DueDatePickerCard
import com.uesteibar.zirkular.ui.pickers.newLabelName
import com.uesteibar.zirkular.ui.theme.Zk

/** The chips of the new-issue sheet that open a picker card. */
enum class DraftProperty {
    Project, Status, Assignee, Due, Epic, Complexity, Labels;

    /** Whether this picker shows a search field (pickers without one must never take focus). */
    val hasSearchField: Boolean get() = this != Complexity
}

private const val HUMAN = "human"

/**
 * The picker cards of the new-issue sheet, over a [NewIssueDraft] instead of an issue. [labels] is every label the
 * sheet knows, those made in it included; [onNewLabel] gets a label typed here.
 */
@Composable
fun DraftPickers(
    open: DraftProperty?,
    draft: NewIssueDraft,
    r: Replica,
    me: String,
    labels: List<String>,
    onDraft: (NewIssueDraft) -> Unit,
    onNewLabel: (String) -> Unit,
    onDismiss: () -> Unit,
    /** The date the sheet shows, which words may have set, and where a date picked here goes. */
    due: Due? = draft.due,
    onPickDue: (Due?) -> Unit = { onDraft(draft.copy(due = it)) },
) {
    ProjectCard(open == DraftProperty.Project, draft, r, me, { onDraft(draft.withProject(r, it)) }, onDismiss)
    StatusCard(open == DraftProperty.Status, draft, { onDraft(draft.copy(status = it)) }, onDismiss)
    AssigneeCard(open == DraftProperty.Assignee, draft, r, { onDraft(draft.copy(assignee = it)) }, onDismiss)
    DueDatePickerCard(
        visible = open == DraftProperty.Due,
        due = due,
        onPick = onPickDue,
        onDismiss = onDismiss,
    )
    EpicCard(open == DraftProperty.Epic, draft, r, { onDraft(draft.copy(epic = it)) }, onDismiss)
    ComplexityCard(open == DraftProperty.Complexity, draft, { onDraft(draft.copy(complexity = it)) }, onDismiss)
    LabelCard(open == DraftProperty.Labels, draft, labels, { onDraft(draft.withLabelToggled(it)) }, onNewLabel, onDismiss)
}

private fun matches(name: String, query: String) = query.isBlank() || name.contains(query.trim(), ignoreCase = true)

@Composable
private fun ProjectCard(visible: Boolean, draft: NewIssueDraft, r: Replica, me: String, pick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val projects = projectsPersonalFirst(r, me).filter { matches(it.name, query) }
    ZkPickerCard(visible, "Project", onDismiss, query, { query = it }, searchPlaceholder = "Project…") {
        items(projects.size, key = { projects[it].id }) { i ->
            val p = projects[i]
            ZkPickerRow(p.name, { pick(p.id); onDismiss() }, selected = p.id == draft.project, leading = { ZkProjectIcon(p) })
        }
    }
}

@Composable
private fun StatusCard(visible: Boolean, draft: NewIssueDraft, pick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val shown = NEW_ISSUE_STATUSES.filter { matches(STATUS_LABEL.getValue(it), query) }
    ZkPickerCard(visible, "Status", onDismiss, query, { query = it }, searchPlaceholder = "Status…") {
        items(shown.size, key = { shown[it] }) { i ->
            val status = shown[i]
            ZkPickerRow(
                STATUS_LABEL.getValue(status),
                { pick(status); onDismiss() },
                selected = status == draft.status,
                leading = { StatusGlyph(IssueStatus.entries.first { it.wire == status }, size = 18.dp) },
            )
        }
    }
}

@Composable
private fun AssigneeCard(visible: Boolean, draft: NewIssueDraft, r: Replica, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val people = assignablePeople(r, draft.project) ?: (activeMembers(r, HUMAN) + activeMembers(r, Member.KIND_AGENT))
    val match = people.filter { matches(it.name, query) }
    val connect = rememberConnectAgent(onDismiss)
    ZkPickerCard(visible, "Assignee", onDismiss, query, { query = it }, searchPlaceholder = "Assign to…") {
        if (query.isBlank()) {
            item("none") { ZkPickerRow("No assignee", { pick(null); onDismiss() }, selected = draft.assignee == null, icon = ZkIcons.UserRound) }
        }
        group("People", match.filter { !it.isAgent }, draft, pick, onDismiss)
        group("Agents", match.filter { it.isAgent }, draft, pick, onDismiss)
        connectAgentRow(query, connect)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.group(
    title: String,
    members: List<Member>,
    draft: NewIssueDraft,
    pick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    if (members.isEmpty()) return
    item("h-$title") { ZkSectionHeader(title) }
    items(members.size, key = { members[it].id }) { i ->
        val m = members[i]
        ZkPickerRow(
            m.name,
            { pick(m.id); onDismiss() },
            selected = draft.assignee == m.id,
            leading = { ZkAvatar(m, size = 22.dp) },
        )
    }
}

@Composable
private fun EpicCard(visible: Boolean, draft: NewIssueDraft, r: Replica, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val epics = projectEpics(r, draft.project).filter { matches(it.name, query) }
    ZkPickerCard(visible, "Epic", onDismiss, query, { query = it }, searchPlaceholder = "Epic…") {
        if (query.isBlank()) {
            item("none") { ZkPickerRow("No epic", { pick(null); onDismiss() }, selected = draft.epic == null, icon = ZkIcons.Layers) }
        }
        items(epics.size, key = { epics[it].id }) { i ->
            val e = epics[i]
            ZkPickerRow(e.name, { pick(e.id); onDismiss() }, selected = draft.epic == e.id, icon = ZkIcons.Layers)
        }
    }
}

@Composable
private fun ComplexityCard(visible: Boolean, draft: NewIssueDraft, pick: (String?) -> Unit, onDismiss: () -> Unit) {
    ZkPickerCard(visible, "Complexity", onDismiss, query = "", onQueryChange = {}, autoFocus = false, searchable = false) {
        item("none") { ZkPickerRow("No complexity", { pick(null); onDismiss() }, selected = draft.complexity == null, icon = ZkIcons.Gauge) }
        items(COMPLEXITIES.size, key = { COMPLEXITIES[it] }) { i ->
            val value = COMPLEXITIES[i]
            ZkPickerRow(COMPLEXITY_LABEL.getValue(value), { pick(value); onDismiss() }, selected = draft.complexity == value, icon = ZkIcons.Gauge)
        }
    }
}

@Composable
private fun LabelCard(
    visible: Boolean,
    draft: NewIssueDraft,
    labels: List<String>,
    toggle: (String) -> Unit,
    create: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val all = (labels + draft.labels).distinct()
    val shown = all.filter { matches(it, query) }
    val fresh = newLabelName(all, query)
    ZkPickerCard(visible, "Labels", onDismiss, query, { query = it }, searchPlaceholder = "Add labels…") {
        items(shown.size, key = { shown[it] }) { i ->
            val label = shown[i]
            ZkPickerRow(label, { toggle(label) }, selected = label in draft.labels, leading = { LabelDot() })
        }
        if (fresh != null) item("create") { ZkPickerRow("Create label “$fresh”", { create(fresh); query = "" }, icon = ZkIcons.Plus) }
    }
}

@Composable
private fun LabelDot() {
    Box(Modifier.size(10.dp).border(BorderStroke(1.5.dp, Zk.colors.t3), CircleShape))
}
