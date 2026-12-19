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
import androidx.compose.ui.unit.lerp

/** How high a floating surface sits: 0 is the web's --shadow (controls), 1 its --shadow-lg (open menus, cards). */
object ZkLift {
    const val Control = 0f
    const val Card = 1f
}

/**
 * A floating surface: the web's soft two-layer shadow, a fill, a hairline edge in dark mode
 * where shadows do not read, clipped to [shape]. [lift] between 0 and 1 blends the shadow
 * from a control's to a card's, so a surface can rise as it opens.
 */
@Composable
fun Modifier.zkFloating(shape: Shape, lift: Float = ZkLift.Control, color: Color = Zk.colors.surface): Modifier {
    val c = Zk.colors
    val t = lift.coerceIn(0f, 1f)
    val near = Shadow(
        radius = lerp(3.dp, 6.dp, t),
        color = c.shadow.copy(alpha = c.shadow.alpha * 0.35f),
        offset = DpOffset(0.dp, lerp(1.dp, 2.dp, t)),
    )
    val far = Shadow(
        radius = lerp(24.dp, 56.dp, t),
        color = c.shadow.copy(alpha = minOf(1f, c.shadow.alpha * (1f + 0.6f * t))),
        spread = lerp((-6).dp, (-12).dp, t),
        offset = DpOffset(0.dp, lerp(8.dp, 20.dp, t)),
    )
    return this
        .dropShadow(shape, far)
        .dropShadow(shape, near)
        .clip(shape)
        .background(color)
        .then(if (c.edge.alpha > 0f) Modifier.border(1.dp, c.edge, shape) else Modifier)
}
