package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/**
 * Linear's text tabs: the chosen one sits on a white pill with a shadow that slides between
 * them, the others are plain grey text. The chosen tab can carry a trailing icon button
 * ([trailingIcon], such as a filter) after a thin divider.
 */
@Composable
fun ZkSegmentedTabs(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    trailingLabel: String? = null,
    onTrailing: () -> Unit = {},
) {
    val c = Zk.colors
    val density = LocalDensity.current
    val starts = remember { mutableStateMapOf<Int, Dp>() }
    val widths = remember { mutableStateMapOf<Int, Dp>() }
    val motion = spring<Dp>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    val indicatorX by animateDpAsState(starts[selected] ?: 0.dp, motion, label = "tabX")
    val indicatorW by animateDpAsState(widths[selected] ?: 0.dp, motion, label = "tabW")

    Box(modifier.height(ZkDimens.tab)) {
        if (widths[selected] != null) {
            Box(Modifier.offset { IntOffset(indicatorX.roundToPx(), 0) }.width(indicatorW).fillMaxHeight().zkFloating(CircleShape))
        }
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEachIndexed { i, label ->
                val isSelected = i == selected
                Row(
                    Modifier
                        .fillMaxHeight()
                        .onPlaced {
                            starts[i] = with(density) { it.positionInParent().x.toDp() }
                            widths[i] = with(density) { it.size.width.toDp() }
                        }
                        .clip(CircleShape)
                        .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) }
                        .semantics { this.selected = isSelected }
                        .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkText(label, style = Zk.type.label, color = if (isSelected) c.t1 else c.t3)
                    if (isSelected && trailingIcon != null) {
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.width(1.dp).height(16.dp).background(c.line2))
                        ZkIconButton(
                            trailingIcon,
                            trailingLabel ?: "Filter",
                            onTrailing,
                            Modifier.padding(start = 2.dp).offset(x = 6.dp),
                            look = ZkButtonLook.Plain,
                            size = 30.dp,
                            iconSize = 16.dp,
                            tint = c.t2,
                        )
                    }
                }
            }
        }
    }
}
