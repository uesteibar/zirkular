package com.uesteibar.zirkular.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One shape of an icon: SVG path data, its stroke width (0 for none) and whether it is filled. */
internal class P(val d: String, val stroke: Float = DEFAULT_STROKE, val fill: Boolean = false)

private const val DEFAULT_STROKE = 1.75f

/** Shapes are drawn in black and tinted by the caller (ZkIcon), like currentColor on the web. */
private fun build(name: String, box: Float, parts: Array<out P>): ImageVector {
    val builder = ImageVector.Builder(name = name, defaultWidth = box.dp, defaultHeight = box.dp, viewportWidth = box, viewportHeight = box)
    for (p in parts) {
        builder.addPath(
            pathData = PathParser().parsePathString(p.d).toNodes(),
            fill = if (p.fill) SolidColor(Color.Black) else null,
            stroke = if (p.stroke > 0f) SolidColor(Color.Black) else null,
            strokeLineWidth = p.stroke,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    return builder.build()
}

/** A line icon on the 24 by 24 Lucide box. */
internal fun icon(name: String, vararg parts: P): ImageVector = build(name, 24f, parts)

/** An agent glyph on the 20 by 20 box. */
internal fun glyph(name: String, vararg parts: P): ImageVector = build(name, 20f, parts)
