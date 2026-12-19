package com.uesteibar.zirkular.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One shape of an icon: SVG path data, its stroke width on the web (0 for none) and whether it is filled. */
internal class P(val d: String, val stroke: Float = WEB_STROKE, val fill: Boolean = false)

/** The web's Lucide stroke, which the generated shapes keep. */
private const val WEB_STROKE = 1.75f

/**
 * The line icons' stroke on Android, on the 24 box: heavier than the web's, as Linear's are.
 * Measured on Linear Android frames: 1.94 dp in menu rows, 2.29 dp in the bottom pill.
 * Ours draws 20 dp in rows and 22 dp in the pill and search button, so 2.4 gives 2.0 dp and
 * 2.2 dp; a weight per surface would differ by about 0.1 px.
 */
private const val LINE_STROKE = 2.4f

/** Shapes are drawn in black and tinted by the caller (ZkIcon), like currentColor on the web. */
private fun build(name: String, box: Float, parts: Array<out P>, weight: Float = 1f): ImageVector {
    val builder = ImageVector.Builder(name = name, defaultWidth = box.dp, defaultHeight = box.dp, viewportWidth = box, viewportHeight = box)
    for (p in parts) {
        builder.addPath(
            pathData = PathParser().parsePathString(p.d).toNodes(),
            fill = if (p.fill) SolidColor(Color.Black) else null,
            stroke = if (p.stroke > 0f) SolidColor(Color.Black) else null,
            strokeLineWidth = p.stroke * weight,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    return builder.build()
}

/** A line icon on the 24 by 24 Lucide box, drawn at [LINE_STROKE]. */
internal fun icon(name: String, vararg parts: P): ImageVector = build(name, 24f, parts, weight = LINE_STROKE / WEB_STROKE)

/** An agent glyph on the 20 by 20 box, drawn as the web draws it. */
internal fun glyph(name: String, vararg parts: P): ImageVector = build(name, 20f, parts)
