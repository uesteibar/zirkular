package com.uesteibar.zirkular.ui.issue

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.currentCoroutineContext

private val FLASH_SPREAD = 4.dp
private const val FLASH_MS = 1200
private val FLASH_EASE = CubicBezierEasing(.22f, 1f, .36f, 1f)

/** A card taller than this share of the page shows its top; any other is centred. */
private const val TALL = 0.7f

/** What was said or asked: one border, no shadow. The fill lifts it off a dark page, where the border alone does not. */
@Composable
internal fun ActivityCard(
    modifier: Modifier = Modifier,
    edge: Color = Zk.colors.line,
    onClick: (() -> Unit)? = null,
    clips: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(ActivityDimens.cardRadius)
    Column(
        modifier
            .fillMaxWidth()
            .then(if (clips) Modifier.clip(shape) else Modifier)
            .background(Zk.colors.surface, shape)
            .border(ActivityDimens.line, edge, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        content = content,
    )
}

/** The quiet fill inside a card. It reads on the card's own fill in light and in dark. */
internal val quietFill: Color
    @Composable get() = Zk.colors.sel.copy(alpha = 0.6f)

/** Where a comment is on the page, for a jump to it, and the flash that shows where the jump landed. */
@OptIn(ExperimentalFoundationApi::class)
@Stable
internal class CommentSpot {
    val requester = BringIntoViewRequester()
    var size = IntSize.Zero
    private val glow = Animatable(0f)

    /** From 1 at once to 0 when the flash is over. */
    val flash: Float get() = glow.value

    /** Brings the card to the middle of a page [viewport] pixels high. */
    suspend fun scrollTo(viewport: Int) {
        val above = if (size.height > viewport * TALL) 0f else (viewport - size.height) / 2f
        requester.bringIntoView(Rect(Offset(0f, -above), Size(size.width.toFloat(), viewport.toFloat())))
    }

    suspend fun flash() {
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return
        glow.snapTo(1f)
        glow.animateTo(0f, tween(FLASH_MS, easing = FLASH_EASE))
    }
}

/** Makes the card a [spot] to jump to, with its flash around it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.spot(spot: CommentSpot): Modifier {
    val color = Zk.colors.line2
    return bringIntoViewRequester(spot.requester)
        .onSizeChanged { spot.size = it }
        .drawBehind {
            val spread = FLASH_SPREAD.toPx() * spot.flash
            if (spread > 0f) {
                drawRoundRect(
                    color,
                    topLeft = Offset(-spread, -spread),
                    size = Size(size.width + spread * 2, size.height + spread * 2),
                    cornerRadius = CornerRadius(ActivityDimens.cardRadius.toPx() + spread),
                )
            }
        }
}
