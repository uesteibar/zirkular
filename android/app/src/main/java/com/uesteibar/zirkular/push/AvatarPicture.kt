package com.uesteibar.zirkular.push

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import com.uesteibar.zirkular.R
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.ui.icons.AGENT_CORNER
import com.uesteibar.zirkular.ui.icons.AvatarFallback
import com.uesteibar.zirkular.ui.icons.GLYPH_SHARE
import com.uesteibar.zirkular.ui.icons.INITIALS_LENGTH
import com.uesteibar.zirkular.ui.icons.INITIALS_SHARE
import com.uesteibar.zirkular.ui.icons.ZkGlyphs
import com.uesteibar.zirkular.ui.icons.decodeAvatarBitmap
import com.uesteibar.zirkular.ui.icons.resolveAvatarMode
import com.uesteibar.zirkular.ui.theme.LightColors
import com.uesteibar.zirkular.widget.widgetIconBitmap
import kotlin.math.roundToInt

private const val SIZE = 192
private const val INITIALS_WEIGHT = "'wght' 600"

// Keeps a dark tile apart from a dark card.
private const val EDGE_WIDTH = 3f
private val EDGE = Color.argb(90, 255, 255, 255)

/**
 * A member's avatar as a notification's large icon: the shapes of `ZkAvatar`, in the light theme's colours
 * whatever the phone's theme, since the card is the system's. A transparent picture sits on white.
 */
fun avatarBitmap(context: Context, member: Member): Bitmap {
    val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val all = RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat())
    val radius = if (member.isAgent) SIZE * AGENT_CORNER else SIZE / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    fun ground(color: Int) {
        paint.color = color
        canvas.drawRoundRect(all, radius, radius, paint)
    }
    val picture = member.avatarImage?.let(::decodeAvatarBitmap)?.asAndroidBitmap()
    when (resolveAvatarMode(member.isAgent, picture != null)) {
        AvatarFallback.Picture -> {
            checkNotNull(picture)
            ground(Color.WHITE)
            // Covers the shape from the middle, as ContentScale.Crop does in the app.
            val scale = SIZE.toFloat() / minOf(picture.width, picture.height)
            paint.shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate((SIZE - picture.width * scale) / 2f, (SIZE - picture.height * scale) / 2f)
                    },
                )
            }
            canvas.drawRoundRect(all, radius, radius, paint)
        }
        AvatarFallback.AgentGlyph -> {
            ground(LightColors.ink.toArgb())
            val side = (SIZE * GLYPH_SHARE).roundToInt()
            paint.colorFilter = PorterDuffColorFilter(LightColors.onInk.toArgb(), PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(widgetIconBitmap(ZkGlyphs.named(member.avatar), side), (SIZE - side) / 2f, (SIZE - side) / 2f, paint)
            paint.colorFilter = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = EDGE_WIDTH
            paint.color = EDGE
            val inset = RectF(all).apply { inset(EDGE_WIDTH / 2, EDGE_WIDTH / 2) }
            canvas.drawRoundRect(inset, radius - EDGE_WIDTH / 2, radius - EDGE_WIDTH / 2, paint)
        }
        AvatarFallback.HumanInitials -> {
            ground(LightColors.avatar.toArgb())
            paint.color = LightColors.t2.toArgb()
            paint.typeface = context.resources.getFont(R.font.geist)
            paint.fontVariationSettings = INITIALS_WEIGHT
            paint.textSize = SIZE * INITIALS_SHARE
            paint.textAlign = Paint.Align.CENTER
            val middle = (paint.ascent() + paint.descent()) / 2
            canvas.drawText(member.avatar.take(INITIALS_LENGTH), SIZE / 2f, SIZE / 2f - middle, paint)
        }
    }
    return bitmap
}
