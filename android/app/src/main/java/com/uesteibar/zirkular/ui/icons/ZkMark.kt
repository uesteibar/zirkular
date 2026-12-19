package com.uesteibar.zirkular.ui.icons

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk

/** The Zirkular mark: a ring and a dot (web/src/ui/icons.tsx Mark, 16 by 16 box). */
@Composable
fun ZkMark(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Zk.colors.t1) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 16f
        drawCircle(color, 5f * u, Offset(8f * u, 8f * u), style = Stroke(1.6f * u))
        drawCircle(color, 1.7f * u, Offset(12.6f * u, 3.6f * u))
    }
}
