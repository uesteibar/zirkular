package com.uesteibar.zirkular.shortcuts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Icon
import androidx.annotation.ColorRes
import androidx.compose.ui.graphics.asAndroidBitmap
import com.uesteibar.zirkular.R
import com.uesteibar.zirkular.ui.icons.decodeAvatarBitmap
import com.uesteibar.zirkular.ui.workspaces.WORKSPACE_SHADES

// An adaptive icon is 108 dp, of which the launcher's mask leaves at least the 66 dp in the middle.
private const val ICON_DP = 108f
private const val SHOWN_DP = 72f
private const val LETTER_DP = 38f
private const val PLUS_ARM_DP = 13f
private const val PLUS_STROKE_DP = 4f
private const val LETTER_WEIGHT = "'wght' 600"
private const val CAPITAL = "H"

/** Draws a [ShortcutIcon] for the launcher, which cannot run the app's composables. */
fun ShortcutIcon.draw(context: Context): Icon {
    val density = context.resources.displayMetrics.density
    val size = (ICON_DP * density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val middle = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    when (this) {
        is ShortcutIcon.Chip -> picture?.let(::decodeAvatarBitmap)?.let {
            // White behind a transparent picture. It fills the 72 dp the launcher shows, not the whole icon.
            canvas.drawColor(Color.WHITE)
            val half = SHOWN_DP * density / 2f
            val shown = RectF(middle - half, middle - half, middle + half, middle + half)
            canvas.drawBitmap(it.asAndroidBitmap(), null, shown, Paint(Paint.FILTER_BITMAP_FLAG))
        } ?: run {
            canvas.drawColor(context.getColor(shade(at)))
            paint.color = context.getColor(R.color.shortcut_letter)
            paint.typeface = context.resources.getFont(R.font.geist)
            paint.fontVariationSettings = LETTER_WEIGHT
            paint.textSize = LETTER_DP * density
            paint.textAlign = Paint.Align.CENTER
            // Centred on the height of a capital: the line box would leave the letter too low.
            val capital = Rect().also { paint.getTextBounds(CAPITAL, 0, CAPITAL.length, it) }
            canvas.drawText(initial, middle, middle + capital.height() / 2f, paint)
        }
        ShortcutIcon.Plus -> {
            canvas.drawColor(context.getColor(R.color.shortcut_plain))
            paint.color = context.getColor(R.color.shortcut_shade_1)
            paint.strokeWidth = PLUS_STROKE_DP * density
            paint.strokeCap = Paint.Cap.ROUND
            val arm = PLUS_ARM_DP * density
            canvas.drawLine(middle - arm, middle, middle + arm, middle, paint)
            canvas.drawLine(middle, middle - arm, middle, middle + arm, paint)
        }
    }
    return Icon.createWithAdaptiveBitmap(bitmap)
}

@ColorRes
private fun shade(at: Int): Int = when (at.coerceAtLeast(0) % WORKSPACE_SHADES) {
    0 -> R.color.shortcut_shade_1
    1 -> R.color.shortcut_shade_2
    else -> R.color.shortcut_shade_3
}
