package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk

/** A thin turning arc for work in progress. */
@Composable
fun ZkSpinner(modifier: Modifier = Modifier, color: Color = Zk.colors.t3, size: Dp = 20.dp) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "turn",
    )
    Canvas(modifier.size(size)) {
        val w = this.size.minDimension * 0.11f
        rotate(turn) {
            drawArc(color.copy(alpha = 0.2f), 0f, 360f, false, style = Stroke(w))
            drawArc(color, 0f, 100f, false, style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}
