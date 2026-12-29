package com.uesteibar.zirkular.ui.views

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.fieldOf
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val BAR_IN_MS = 180
private const val BAR_OUT_MS = 140
private const val DISABLED_ALPHA = 0.4f
private val BAR_CONTROL = 34.dp
private val CHIP_VALUE_MAX = 180.dp

/** A word of the bar before its chips. */
@Immutable
data class BarAction(val label: String, val strong: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * What is changed on the page, under its pills: [actions] and then the filters, in one row that scrolls sideways. It
 * grows into place, so that the list under it moves with it and does not jump.
 */
@Composable
fun ViewBar(
    visible: Boolean,
    replica: Replica,
    filters: List<ViewFilter>,
    actions: List<BarAction>,
    onFilter: ((List<ViewFilter>) -> List<ViewFilter>) -> Unit,
    onOpenValues: (FilterField) -> Unit,
    onAdd: () -> Unit,
) {
    // On its way out the bar still says what it said.
    var said by remember { mutableStateOf(filters to actions) }
    if (visible) said = filters to actions
    AnimatedVisibility(
        visible,
        enter = expandVertically(tween(BAR_IN_MS)) + fadeIn(tween(BAR_IN_MS)),
        exit = shrinkVertically(tween(BAR_OUT_MS)) + fadeOut(tween(BAR_OUT_MS)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = ZkDimens.page, end = ZkDimens.page, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            said.second.forEach { BarButton(it) }
            FilterChips(replica, said.first, onFilter, onOpenValues, onAdd)
        }
    }
}

@Composable
private fun BarButton(action: BarAction) {
    val c = Zk.colors
    Box(
        Modifier
            .height(BAR_CONTROL)
            .alpha(if (action.enabled) 1f else DISABLED_ALPHA)
            .clip(CircleShape)
            .then(if (action.strong) Modifier.background(c.ink) else Modifier)
            .clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = if (action.strong) 14.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZkText(action.label, style = Zk.type.label, color = if (action.strong) c.onInk else c.t2)
    }
}

/** A chip for each filter, and "+" for another. */
@Composable
private fun FilterChips(
    replica: Replica,
    filters: List<ViewFilter>,
    onFilter: ((List<ViewFilter>) -> List<ViewFilter>) -> Unit,
    onOpenValues: (FilterField) -> Unit,
    onAdd: () -> Unit,
) {
    val c = Zk.colors
    filters.forEach { filter ->
        FilterChip(
            replica,
            filter,
            onSwitch = { fieldOf(filter)?.let { field -> onFilter { it.withOp(field, !filter.isNot) } } },
            onOpenValues = { fieldOf(filter)?.let(onOpenValues) },
            onRemove = { onFilter { it.without(filter.field) } },
        )
    }
    Box(
        Modifier.height(BAR_CONTROL).clip(CircleShape).background(c.sel).clickable(role = Role.Button, onClick = onAdd)
            .semantics { contentDescription = "Add filter" }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(ZkIcons.Plus, tint = c.t2, size = 14.dp)
    }
}

/** `Field · is · value`: the middle switches "is" and "is not", the end opens the values, the x takes it away. */
@Composable
private fun FilterChip(replica: Replica, filter: ViewFilter, onSwitch: () -> Unit, onOpenValues: () -> Unit, onRemove: () -> Unit) {
    val c = Zk.colors
    val name = fieldLabel(filter)
    Row(Modifier.height(BAR_CONTROL).clip(CircleShape).background(c.sel), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.padding(start = 11.dp, end = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZkIcon(filterIcon(fieldOf(filter)), tint = c.t2, size = 14.dp)
            ZkText(name, style = Zk.type.label, color = c.t1)
        }
        ChipPart("Switch between is and is not", onSwitch) { ZkText(opWords(filter), style = Zk.type.label, color = c.t3) }
        ChipPart("Choose values", onOpenValues) {
            ZkText(valueWords(replica, filter), Modifier.widthIn(max = CHIP_VALUE_MAX), style = Zk.type.label, color = c.t1)
        }
        ChipIcon(ZkIcons.X, "Remove $name filter", onRemove)
    }
}

@Composable
private fun ChipPart(label: String, onClick: () -> Unit, content: @Composable () -> Unit) = Box(
    Modifier.fillMaxHeight().clickable(onClickLabel = label, role = Role.Button, onClick = onClick).padding(horizontal = 5.dp),
    contentAlignment = Alignment.Center,
) { content() }

@Composable
private fun ChipIcon(icon: ImageVector, label: String, onClick: () -> Unit) = Box(
    Modifier.fillMaxHeight().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }
        .padding(start = 5.dp, end = 11.dp),
    contentAlignment = Alignment.Center,
) { ZkIcon(icon, tint = Zk.colors.t3, size = 13.dp) }
