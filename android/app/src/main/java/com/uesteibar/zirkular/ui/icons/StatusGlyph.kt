package com.uesteibar.zirkular.ui.icons

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.ui.theme.Zk

/** Grey steps for the status circles: from quiet (backlog) to strong (done). */
private class StatusInk(val backlog: Color, val todo: Color, val active: Color, val review: Color, val done: Color, val canceled: Color, val mark: Color)

private val lightInk = StatusInk(Color(0xFF9B9BA4), Color(0xFF8B8B94), Color(0xFF52525B), Color(0xFF3F3F46), Color(0xFF27272A), Color(0xFFA1A1AA), Color.White)
private val darkInk = StatusInk(Color(0xFF6A6A73), Color(0xFF7C7C85), Color(0xFFA1A1AA), Color(0xFFC6C6CC), Color(0xFFE4E4E7), Color(0xFF5E5E67), Color(0xFF0E0E10))

/** The web's status circles (web/src/ui/icons.tsx STATUS_SVG), drawn on its 14 by 14 box. */
@Composable
fun StatusGlyph(status: IssueStatus, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val ink = if (Zk.colors.isDark) darkInk else lightInk
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 14f
        val c = Offset(7 * u, 7 * u)
        val ring = Stroke(width = 1.5f * u)
        fun circle(color: Color, style: Stroke = ring) = drawCircle(color, 5.6f * u, c, style = style)
        when (status) {
            IssueStatus.Backlog -> circle(ink.backlog, Stroke(1.5f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.5f * u, 2.05f * u))))
            IssueStatus.Todo -> circle(ink.todo)
            IssueStatus.InProgress -> {
                circle(ink.active)
                pie(ink.active, c, 3.6f * u, sweep = 180f)
            }
            IssueStatus.Waiting -> {
                circle(ink.active)
                lines(ink.active, 1.4f * u, 7f, 4f, 7f, 7.2f, 9f, 8.4f, unit = u)
            }
            IssueStatus.InReview -> {
                circle(ink.review)
                pie(ink.review, c, 3.6f * u, sweep = 270f)
            }
            IssueStatus.Done -> {
                drawCircle(ink.done, 6.3f * u, c)
                lines(ink.mark, 1.5f * u, 4.4f, 7.2f, 6.2f, 9f, 9.7f, 5.3f, unit = u)
            }
            IssueStatus.Canceled -> {
                drawCircle(ink.canceled, 6.3f * u, c)
                lines(ink.mark, 1.5f * u, 5f, 5f, 9f, 9f, unit = u)
                lines(ink.mark, 1.5f * u, 9f, 5f, 5f, 9f, unit = u)
            }
        }
    }
}

/** A filled slice from twelve o'clock, clockwise. */
private fun DrawScope.pie(color: Color, center: Offset, radius: Float, sweep: Float) =
    drawArc(color, -90f, sweep, useCenter = true, topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2))

private fun DrawScope.lines(color: Color, width: Float, vararg xy: Float, unit: Float) {
    val points = xy.toList().chunked(2) { (x, y) -> Offset(x, y) }
    val path = Path().apply {
        points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * unit, p.y * unit) else lineTo(p.x * unit, p.y * unit) }
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
