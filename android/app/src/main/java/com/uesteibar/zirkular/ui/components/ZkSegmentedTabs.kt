package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/** A longer name ends in an ellipsis, so that one tab does not fill the row. */
private val TAB_LABEL_MAX = 200.dp

/** What shows beside the chosen tab once it is in view. */
private val TAB_MARGIN = 20.dp

/**
 * Linear's text tabs: the chosen one sits on a white pill with a shadow that slides between
 * them, the others are plain grey text. The chosen tab can carry a trailing icon button
 * ([trailingIcon], such as a filter) after a thin divider, with [trailingCount] on its corner unless it is 0.
 * In a row that scrolls, the chosen one is brought into view. [onHold] is a long press on a tab, and [overTab] is
 * laid on it, such as the menu it opens.
 */
@Composable
fun ZkSegmentedTabs(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    trailingLabel: String? = null,
    trailingCount: Int = 0,
    onTrailing: () -> Unit = {},
    onHold: ((Int) -> Unit)? = null,
    holdLabel: String? = null,
    overTab: @Composable BoxScope.(Int) -> Unit = {},
) {
    val density = LocalDensity.current
    val starts = remember { mutableStateMapOf<Int, Dp>() }
    val widths = remember { mutableStateMapOf<Int, Dp>() }
    // The pill slides between tabs, and is just there under the one the row opens with.
    var settled by remember { mutableStateOf(false) }
    val motion = if (settled) spring<Dp>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow) else snap()
    val indicatorX by animateDpAsState(starts[selected] ?: 0.dp, motion, label = "tabX")
    val indicatorW by animateDpAsState(widths[selected] ?: 0.dp, motion, label = "tabW")
    val intoView = rememberTabInView(selected, widths[selected]) { settled = true }

    val end: @Composable RowScope.() -> Unit = { if (trailingIcon != null) TabButton(trailingIcon, trailingLabel ?: "Filter", trailingCount, onTrailing) }
    Box(modifier.height(ZkDimens.tab)) {
        if (widths[selected] != null) {
            Box(Modifier.offset { IntOffset(indicatorX.roundToPx(), 0) }.width(indicatorW).fillMaxHeight().zkFloating(CircleShape))
        }
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .onPlaced {
                            starts[i] = with(density) { it.positionInParent().x.toDp() }
                            widths[i] = with(density) { it.size.width.toDp() }
                        }
                        .then(if (i == selected) Modifier.bringIntoViewRequester(intoView) else Modifier),
                ) {
                    Tab(label, i == selected, onClick = { onSelect(i) }, onHold = onHold?.let { hold -> { hold(i) } }, holdLabel) { end() }
                    overTab(i)
                }
            }
        }
    }
}

/** Scrolls the chosen tab into view, with room at its sides, each time it is another one or its name changes. [onPlaced] runs before. */
@Composable
private fun rememberTabInView(selected: Int, width: Dp?, onPlaced: () -> Unit): BringIntoViewRequester {
    val density = LocalDensity.current
    val intoView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected, width) {
        if (width == null) return@LaunchedEffect
        withFrameNanos { }
        onPlaced()
        intoView.bringIntoView(with(density) { Rect(-TAB_MARGIN.toPx(), 0f, (width + TAB_MARGIN).toPx(), ZkDimens.tab.toPx()) })
    }
    return intoView
}

/** One tab. [end] is what the chosen one carries. */
@Composable
private fun Tab(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    onHold: (() -> Unit)?,
    holdLabel: String?,
    end: @Composable RowScope.() -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .combinedClickable(
                remember { MutableInteractionSource() },
                null,
                role = Role.Tab,
                onLongClickLabel = holdLabel,
                onLongClick = onHold,
                onClick = onClick,
            )
            .semantics { this.selected = isSelected }
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(label, Modifier.widthIn(max = TAB_LABEL_MAX), style = Zk.type.label, color = if (isSelected) c.t1 else c.t3)
        if (isSelected) end()
    }
}

@Composable
private fun RowScope.TabButton(icon: ImageVector, label: String, count: Int, onClick: () -> Unit) {
    val c = Zk.colors
    Spacer(Modifier.width(10.dp))
    Box(Modifier.width(1.dp).height(16.dp).background(c.line2))
    Box(Modifier.padding(start = 2.dp).offset(x = 6.dp)) {
        ZkIconButton(
            icon,
            if (count > 0) "$label, $count" else label,
            onClick,
            look = ZkButtonLook.Plain,
            size = 30.dp,
            iconSize = 16.dp,
            tint = c.t2,
        )
        if (count > 0) TabCount(count, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun TabCount(count: Int, modifier: Modifier) {
    val c = Zk.colors
    Box(
        modifier.widthIn(min = 15.dp).clip(CircleShape).background(c.ink).padding(horizontal = 4.dp).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        ZkText("$count", style = Zk.type.caption.copy(fontSize = 10.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold), color = c.onInk)
    }
}
