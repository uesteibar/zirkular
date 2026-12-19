package com.uesteibar.zirkular.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/** How high a floating surface sits: the soft CSS-like shadows of the web's --shadow and --shadow-lg. */
enum class ZkElevation { Low, High }

/**
 * A floating surface: soft two-layer shadow, fill, a hairline edge in dark mode, clipped
 * to [shape]. Used by the pill, round buttons, popovers, cards and the active tab.
 */
@Composable
fun Modifier.zkFloating(
    shape: Shape,
    elevation: ZkElevation = ZkElevation.Low,
    color: Color = Zk.colors.surface,
): Modifier {
    val c = Zk.colors
    val near = c.shadow.copy(alpha = c.shadow.alpha * 0.35f)
    val (tight, wide) = when (elevation) {
        ZkElevation.Low -> Shadow(3.dp, near, offset = DpOffset(0.dp, 1.dp)) to
            Shadow(24.dp, c.shadow, spread = (-6).dp, offset = DpOffset(0.dp, 8.dp))
        ZkElevation.High -> Shadow(6.dp, near, offset = DpOffset(0.dp, 2.dp)) to
            Shadow(56.dp, c.shadow.copy(alpha = minOf(1f, c.shadow.alpha * 1.6f)), spread = (-12).dp, offset = DpOffset(0.dp, 20.dp))
    }
    return this
        .dropShadow(shape, wide)
        .dropShadow(shape, tight)
        .clip(shape)
        .background(color)
        .then(if (c.edge.alpha > 0f) Modifier.border(1.dp, c.edge, shape) else Modifier)
}
