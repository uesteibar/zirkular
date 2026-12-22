package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/** Room around the card inside the popup window, so its shadow is not cut off. */
private val ShadowRoom = 32.dp

/**
 * A menu anchored at the control that opened it: put it in the same Box as that control.
 * The card opens just below it, its end edge on the control's end edge ([alignEnd]) or its
 * start on its start, growing from that corner. No scrim; a tap outside or back closes it.
 * Fill it with [ZkPopoverItem] and [ZkPopoverDivider].
 */
@Composable
fun ZkPopoverMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = expanded
    if (!state.currentState && !state.targetState) return
    val density = LocalDensity.current
    val position = remember(alignEnd, density) {
        AnchorBelow(alignEnd, room = with(density) { ShadowRoom.roundToPx() }, gap = with(density) { 8.dp.roundToPx() }, margin = with(density) { 12.dp.roundToPx() })
    }
    Popup(popupPositionProvider = position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        val transition = rememberTransition(state, label = "popover")
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 900f) else tween(120) },
            label = "open",
        ) { if (it) 1f else 0f }
        Box(Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss).padding(ShadowRoom)) {
            Column(
                modifier
                    .graphicsLayer {
                        alpha = p
                        val s = lerp(0.92f, 1f, p)
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(if (alignEnd) 1f else 0f, 0f)
                    }
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 200.dp, max = 300.dp)
                    .zkFloating(RoundedCornerShape(ZkDimens.popoverRadius), lift = 0.7f)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(vertical = 6.dp),
                content = content,
            )
        }
    }
}

/** A row of a popover: icon and label, maybe a chevron for a submenu. [strong] marks a destructive choice. */
@Composable
fun ZkPopoverItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    chevron: Boolean = false,
    strong: Boolean = false,
    trailing: String? = null,
    note: String? = null,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .then(if (note == null) Modifier.height(ZkDimens.menuRow) else Modifier.heightIn(min = ZkDimens.menuRow))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = if (note == null) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            ZkIcon(icon, tint = if (strong) c.t1 else c.t2, size = 18.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            ZkText(label, style = if (strong) Zk.type.body.copy(fontWeight = FontWeight.SemiBold) else Zk.type.body)
            // Why the row cannot be picked: a finger has no tooltip.
            if (note != null) ZkText(note, style = Zk.type.secondary, color = c.t3, maxLines = 2)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            ZkText(trailing, style = Zk.type.secondary, color = c.t3)
        }
        if (chevron) {
            Spacer(Modifier.width(8.dp))
            ZkIcon(ZkIcons.ChevronRight, tint = c.t3, size = 16.dp)
        }
    }
}

/** A line between groups of popover rows. */
@Composable
fun ZkPopoverDivider() = ZkDivider(Modifier.padding(horizontal = 16.dp, vertical = 5.dp))

/** Puts the popup under its anchor, end or start aligned, kept inside the window. */
private class AnchorBelow(val alignEnd: Boolean, val room: Int, val gap: Int, val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val end = alignEnd == (layoutDirection == LayoutDirection.Ltr)
        val x = if (end) anchorBounds.right - popupContentSize.width + room else anchorBounds.left - room
        val maxX = windowSize.width - popupContentSize.width + room - margin
        val below = anchorBounds.bottom + gap - room
        val y = if (below + popupContentSize.height - room > windowSize.height - margin) {
            anchorBounds.top - gap - popupContentSize.height + room
        } else {
            below
        }
        return IntOffset(x.coerceIn(minOf(margin - room, maxX), maxOf(margin - room, maxX)), y)
    }
}
