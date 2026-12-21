package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlin.math.roundToInt

/** Longest a description or a comment shows before it is cut. The web keeps the same numbers. */
const val DESCRIPTION_LINES = 16
const val COMMENT_LINES = 5

private const val CLAMP_MS = 220
private const val READ_ALL = "Read all"
private const val SHOW_LESS = "Show less"
private val CLAMP_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val FADE_HEIGHT = 48.dp
/** Content this close to the limit is not cut. */
private val CUT_SLACK = 2.dp

/**
 * Shows at most [lines] rendered lines of [content]. Taller content fades out into [surface] at the cut and gets
 * a "Read all" link that opens it in place; content that fits is left alone. Nothing is remembered beyond this
 * composition. [expandOnFocus] opens it too, for a caret that lands in a cut description, and only "Show less" closes it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Clamp(
    lines: Int,
    modifier: Modifier = Modifier,
    expandOnFocus: Boolean = false,
    lineHeight: TextUnit = Zk.type.body.lineHeight,
    surface: Color = Zk.colors.bg,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val limit = with(density) { lineHeight.toPx() * lines }
    val slack = with(density) { CUT_SLACK.toPx() }
    val fadePx = with(density) { FADE_HEIGHT.toPx() }
    var natural by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var everOpened by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val top = remember { BringIntoViewRequester() }
    val cut = natural > limit + slack

    LaunchedEffect(expandOnFocus) { if (expandOnFocus) open = true }
    LaunchedEffect(open) {
        if (open) everOpened = true
        progress.animateTo(if (open) 1f else 0f, tween(CLAMP_MS, easing = CLAMP_EASE))
        // Closing from far down leaves the top off screen: bring it back.
        if (!open && everOpened) top.bringIntoView()
    }

    Column(modifier.bringIntoViewRequester(top)) {
        Box(
            Modifier
                .clipToBounds()
                .drawWithContent {
                    drawContent()
                    if (natural > limit + slack) {
                        val alpha = 1f - progress.value
                        if (alpha > 0f) {
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(surface.copy(alpha = 0f), surface),
                                    startY = size.height - fadePx,
                                    endY = size.height,
                                ),
                                topLeft = Offset(0f, size.height - fadePx),
                                alpha = alpha,
                            )
                        }
                    }
                }
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                    if (natural != placeable.height) natural = placeable.height
                    val shown = if (placeable.height > limit + slack) (limit + (placeable.height - limit) * progress.value).roundToInt() else placeable.height
                    layout(placeable.width, shown) { placeable.place(0, 0) }
                },
        ) { content() }
        if (cut) {
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .clickable(role = Role.Button) { open = !open }
                    .semantics { contentDescription = if (open) SHOW_LESS else READ_ALL },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ZkText(if (open) SHOW_LESS else READ_ALL, style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = Zk.colors.t2)
                ZkIcon(if (open) ZkIcons.ChevronUp else ZkIcons.ChevronDown, tint = Zk.colors.t2, size = 14.dp)
            }
        }
    }
}
