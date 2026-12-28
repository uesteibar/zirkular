package com.uesteibar.zirkular.ui.views

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.issueStatusOf
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.zkFloating

private const val ARCHIVED = "Archived"

/** Where the filter menu is: closed, on the fields, or on the values of one. */
@Stable
class FilterMenuState private constructor(open: Boolean, field: FilterField?, fromFields: Boolean) {
    constructor() : this(false, null, false)

    var open by mutableStateOf(open)
        private set

    /** Null on the list of fields. */
    var field by mutableStateOf(field)
        private set

    /** The values were reached through the fields, so going back leads there. */
    var fromFields by mutableStateOf(fromFields)
        private set

    fun openFields() {
        field = null
        fromFields = false
        open = true
    }

    fun openValues(of: FilterField) {
        fromFields = open
        field = of
        open = true
    }

    fun back() = openFields()

    fun close() {
        open = false
    }

    companion object {
        val Saver = listSaver<FilterMenuState, Any>(
            save = { listOf(it.open, it.field?.name.orEmpty(), it.fromFields) },
            restore = { (open, field, fromFields) ->
                FilterMenuState(open as Boolean, FilterField.entries.firstOrNull { it.name == field }, fromFields as Boolean)
            },
        )
    }
}

@Composable
fun rememberFilterMenu(): FilterMenuState = rememberSaveable(saver = FilterMenuState.Saver) { FilterMenuState() }

/**
 * The menu of a page's filters: the fields, each with its values, and a search that goes over the values of all of
 * them. Every value is a check: the card stays open while several are picked. [projectId] is null in All projects.
 */
@Composable
fun FilterMenu(
    state: FilterMenuState,
    replica: Replica,
    projectId: String?,
    filters: List<ViewFilter>,
    onFilter: ((List<ViewFilter>) -> List<ViewFilter>) -> Unit,
    /** Whether the search field takes the keyboard as the card opens: over a form that has it. */
    takesKeyboard: Boolean = false,
    onClose: () -> Unit = {},
) {
    var query by rememberSheetQuery(state.open)
    // Another step starts its search from nothing. The step it opens on, or comes back on, keeps what is typed.
    var searched by remember { mutableStateOf(state.field) }
    LaunchedEffect(state.field) {
        if (searched != state.field) query = ""
        searched = state.field
    }
    val field = state.field
    val filter = field?.let(filters::of)
    val choices = remember(replica, projectId, filters, field, query) {
        when {
            field != null -> filterChoices(replica, field, projectId, filters).matching(query)
            query.isBlank() -> emptyList()
            else -> searchChoices(replica, projectId, filters, query)
        }
    }
    val close = {
        state.close()
        onClose()
    }
    ZkPickerCard(
        visible = state.open,
        title = field?.label ?: "Filter",
        onDismiss = close,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = if (field == null) "Filter…" else "Search",
        autoFocus = takesKeyboard,
        onBack = state::back.takeIf { state.fromFields },
        titleEnd = filter?.let { on -> { OpSwitch(on.isNot) { isNot -> onFilter { it.withOp(field, isNot) } } } },
    ) {
        if (field == null && query.isBlank()) {
            fieldRows(filterFields(projectId), filters, state::openValues)
        } else {
            valueRows(choices, replica, withField = field == null) { picked -> onFilter { it.toggled(picked.field, picked.value) } }
        }
    }
}

private fun LazyListScope.fieldRows(fields: List<FilterField>, filters: List<ViewFilter>, onOpen: (FilterField) -> Unit) {
    items(fields, key = { "field:${it.wire}" }) { field ->
        ZkPickerRow(
            label = field.label,
            onClick = { onOpen(field) },
            icon = filterIcon(field),
            trailing = filters.of(field)?.values?.size?.toString(),
            chevron = true,
        )
    }
}

private fun LazyListScope.valueRows(choices: List<FilterChoice>, replica: Replica, withField: Boolean, onPick: (FilterChoice) -> Unit) {
    items(choices, key = { "${it.field.wire}:${it.value}" }) { choice ->
        ZkPickerRow(
            label = choice.label,
            onClick = { onPick(choice) },
            selected = choice.checked,
            trailing = choice.note ?: ARCHIVED.takeIf { choice.archived } ?: choice.field.label.takeIf { withField },
            leading = { ChoiceIcon(choice, replica) },
        )
    }
    if (choices.isEmpty()) {
        item("nothing") {
            ZkText("Nothing matches", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), style = Zk.type.secondary, color = Zk.colors.t3)
        }
    }
}

@Composable
private fun ChoiceIcon(choice: FilterChoice, replica: Replica) {
    val c = Zk.colors
    val member = replica.members[choice.value].takeIf { choice.field == FilterField.Assignee }
    when {
        choice.isNone -> ZkIcon(ZkIcons.X, tint = c.t2, size = 18.dp)
        member != null -> ZkAvatar(member, size = 18.dp)
        choice.field == FilterField.Status -> StatusGlyph(issueStatusOf(choice.value))
        choice.field == FilterField.Label -> Box(Modifier.size(7.dp).clip(CircleShape).background(c.t3))
        else -> ZkIcon(filterIcon(choice.field), tint = c.t2, size = 18.dp)
    }
}

/** "is" or "is not", for the filter whose values are on screen. */
@Composable
private fun OpSwitch(isNot: Boolean, onPick: (isNot: Boolean) -> Unit) {
    val c = Zk.colors
    Row(Modifier.clip(CircleShape).background(c.sel).padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
        for (not in listOf(false, true)) {
            val on = not == isNot
            Box(
                Modifier
                    .then(if (on) Modifier.zkFloating(CircleShape) else Modifier.clip(CircleShape))
                    .selectable(on, role = Role.RadioButton) { onPick(not) }
                    .height(32.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                ZkText(if (not) "is not" else "is", style = Zk.type.label, color = if (on) c.t1 else c.t3)
            }
        }
    }
}

fun filterIcon(field: FilterField?): ImageVector = when (field) {
    FilterField.Status -> ZkIcons.CircleDot
    FilterField.Assignee -> ZkIcons.UserRound
    FilterField.Epic -> ZkIcons.Layers
    FilterField.Label -> ZkIcons.Tag
    FilterField.Due -> ZkIcons.Calendar
    FilterField.Complexity -> ZkIcons.Gauge
    null -> ZkIcons.Funnel
}
