package com.uesteibar.zirkular.ui.pulse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.PulseAnswer
import com.uesteibar.zirkular.api.PulseChoice
import com.uesteibar.zirkular.api.PulsePeriod
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.pulse.SincePick
import com.uesteibar.zirkular.pulse.finishedLabel
import com.uesteibar.zirkular.pulse.menuChoices
import com.uesteibar.zirkular.pulse.momentOf
import com.uesteibar.zirkular.pulse.pickedMoment
import com.uesteibar.zirkular.pulse.sinceStart
import com.uesteibar.zirkular.pulse.sinceWords
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkListSheet
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerCheckRow
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.inbox.ALL_PROJECTS_LABEL
import com.uesteibar.zirkular.ui.lists.issueStatusOf
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

internal const val YOU = "You"
private const val ALL_KEY = "all"

/** Lists with more rows than this get a field that filters them by name. */
internal const val ROWS_WITHOUT_SEARCH = 8
internal val RowPicture = 28.dp

internal fun slotLabel(slot: String) = when (slot) {
    PulseSlot.PERIOD -> "Period"
    PulseSlot.MEMBERS -> "Members"
    else -> "Projects"
}

private const val SINCE_UNPICKED = "Since a time…"

/**
 * The periods. One is chosen, and choosing closes the list. The last row picks a moment instead: it shows the last
 * days and the ruler under the rows, and the list stays until that is done with.
 *
 * @param opening a new one for each time it opens: the moment starts as it is kept.
 */
@Composable
internal fun PeriodPicker(
    visible: Boolean,
    opening: Int,
    picked: String,
    answer: PulseAnswer,
    replica: Replica,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val now = rememberNow()
    val at = now.toInstant().toEpochMilli()
    val tell by rememberUpdatedState(onPick)
    val close by rememberUpdatedState(onDismiss)
    val since = remember(opening) {
        SincePick({ tell(it) }, { close() }).apply {
            val kept = System.currentTimeMillis()
            pickedMoment(picked, kept)?.let { show(it, kept) }
        }
    }
    // A period the server does not offer any more was answered with another one.
    val chosen = if (since.at != null) PulsePeriod.SINCE else answer.periods.find { it.id == picked }?.id ?: answer.period.id
    // Until the reader changes it, the row says what is kept, which can be before the days the picker has.
    val said = since.at?.let { if (since.changed) it else momentOf(picked) ?: it }
    ZkPickerCard(
        visible = visible,
        title = slotLabel(PulseSlot.PERIOD),
        onDismiss = onDismiss,
        query = "",
        onQueryChange = {},
        searchable = false,
        onScrimTap = since::leave,
        footer = { SincePart(since, now, visible) },
    ) {
        items(answer.periods, key = { it.id }) { period ->
            ZkPickerRow(
                label = period.text,
                onClick = {
                    onPick(period.id)
                    onDismiss()
                },
                selected = period.id == chosen,
                leadingSize = RowPicture,
            ) { PulseTile(PulseSlot.PERIOD, period.id, answer, replica, RowPicture) }
        }
        item(key = PulsePeriod.SINCE) {
            ZkPickerRow(
                label = said?.let { "Since ${sinceWords(it, at)}" } ?: SINCE_UNPICKED,
                onClick = { since.open(answer.since, at) },
                selected = chosen == PulsePeriod.SINCE,
                leadingSize = RowPicture,
            ) { ClockTile(said ?: sinceStart(answer.since, at), RowPicture) }
        }
    }
}

/** The rows of a list while it is open, which new answers do not move. */
private class HeldRows {
    private var rows = emptyList<PulseChoice>()

    fun with(now: List<PulseChoice>): List<PulseChoice> = menuChoices(rows, now).also { rows = it }
}

/**
 * The projects or the members. It takes several, and stays open: the page changes behind it.
 * The row for all of them clears the others and closes it.
 *
 * @param opening a new one for each time it opens: the rows start in the order of the last answer.
 */
@Composable
internal fun FilterPicker(
    visible: Boolean,
    opening: Int,
    slot: String,
    picked: List<String>,
    answer: PulseAnswer,
    replica: Replica,
    meId: String,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ofMembers = slot == PulseSlot.MEMBERS
    val held = remember(opening) { HeldRows() }
    val rows = held.with(if (ofMembers) answer.choices.members else answer.choices.projects)
    var query by rememberSheetQuery(visible)
    val wanted = query.trim()
    ZkPickerCard(
        visible = visible,
        title = slotLabel(slot),
        onDismiss = onDismiss,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = "Filter by name",
        autoFocus = false,
        searchable = rows.size > ROWS_WITHOUT_SEARCH,
    ) {
        if (wanted.isEmpty()) {
            item(key = ALL_KEY) {
                ZkPickerCheckRow(
                    label = if (ofMembers) answer.choices.everyoneLabel else ALL_PROJECTS_LABEL,
                    checked = picked.isEmpty(),
                    onClick = {
                        onAll()
                        onDismiss()
                    },
                    detail = finishedLabel(if (ofMembers) answer.choices.everyone else answer.choices.allProjects),
                    leadingSize = RowPicture,
                ) { ZkIcon(if (ofMembers) ZkIcons.Users else ZkIcons.Kanban, tint = Zk.colors.t2) }
            }
        }
        items(rows.filter { it.name.contains(wanted, ignoreCase = true) }, key = { it.id }) { choice ->
            ZkPickerCheckRow(
                label = if (choice.id == meId) YOU else choice.name,
                checked = choice.id in picked,
                onClick = { onToggle(choice.id) },
                detail = finishedLabel(choice.finished),
                leadingSize = RowPicture,
            ) { PulseTile(slot, choice.id, answer, replica, RowPicture) }
        }
    }
}

/** The issues behind some words. */
internal data class IssueList(val title: String, val keys: List<String>) {
    companion object {
        val Saver = listSaver<IssueList, String>({ listOf(it.title) + it.keys }, { IssueList(it.first(), it.drop(1)) })
    }
}

@Composable
internal fun IssueListSheet(visible: Boolean, list: IssueList, replica: Replica, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    ZkListSheet(visible, onDismiss, list.title) {
        items(list.keys, key = { it }) { key -> IssueLine(key, replica) { onOpen(key) } }
    }
}

/** One issue of the list. One the phone does not have yet shows its key alone. */
@Composable
private fun IssueLine(key: String, replica: Replica, onClick: () -> Unit) {
    val c = Zk.colors
    val issue = replica.issues[key]
    val project = issue?.let { replica.projects[it.projectId]?.name }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = ZkDimens.pickerRow)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            if (issue != null) StatusGlyph(issueStatusOf(issue.status), size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (issue != null) ZkText(issue.title)
            ZkText(listOfNotNull(key, project).joinToString(" · "), style = Zk.type.secondary, color = c.t3)
        }
    }
}
