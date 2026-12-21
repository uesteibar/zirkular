package com.uesteibar.zirkular.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import java.util.concurrent.ConcurrentHashMap

private val bitmaps = ConcurrentHashMap<Pair<String, Int>, Bitmap>()

/**
 * A [ZkIcons][com.uesteibar.zirkular.ui.icons.ZkIcons] shape drawn in black at [sizePx], for a widget's
 * ImageView: a widget cannot draw an ImageVector, and the view's tint colours the bitmap for light or dark.
 */
fun widgetIconBitmap(icon: ImageVector, sizePx: Int): Bitmap = bitmaps.getOrPut(icon.name to sizePx) {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(sizePx / icon.viewportWidth, sizePx / icon.viewportHeight)
    draw(icon.root, canvas)
    bitmap
}

private fun draw(group: VectorGroup, canvas: Canvas) {
    for (node in group) {
        when (node) {
            is VectorPath -> draw(node, canvas)
            is VectorGroup -> {
                canvas.save()
                canvas.translate(node.translationX + node.pivotX, node.translationY + node.pivotY)
                canvas.rotate(node.rotation)
                canvas.scale(node.scaleX, node.scaleY)
                canvas.translate(-node.pivotX, -node.pivotY)
                draw(node, canvas)
                canvas.restore()
            }
        }
    }
}

private fun draw(shape: VectorPath, canvas: Canvas) {
    val path = shape.pathData.toPath().asAndroidPath()
    if (shape.fill != null) {
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL })
    }
    if (shape.stroke != null && shape.strokeLineWidth > 0f) {
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = shape.strokeLineWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, stroke)
    }
}
