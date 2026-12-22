package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import kotlin.math.roundToInt

/** How many steps the page takes to scroll by a screen. */
private const val STEPS = 4

/**
 * The part of a list to draw when [above] pixels of it are over the top of a [screen]. It goes by steps, so that a scroll
 * draws a few items now and then, and not some in each frame or a whole screen of them in one. A step more at each end
 * is room for what is over the page, such as its header.
 */
internal fun drawnPart(above: Int, screen: Int): IntRange {
    val step = screen / STEPS + 1
    val first = above.floorDiv(step) * step
    return first - step..first + screen + 2 * step
}

/**
 * Which items of a long list are near the screen. The page is one column, and each frame replays all that a column drew,
 * seen or not: with a long history, most of the work of a frame. So the items far from the screen draw nothing.
 */
@Stable
internal class NearScreen(private val page: ScrollState) {
    private var listTop by mutableIntStateOf(0)
    private val drawn by derivedStateOf { page.viewportSize.takeIf { it > 0 }?.let { drawnPart(page.value - listTop, it) } }

    /** Goes on the list itself. */
    val list = Modifier.onGloballyPositioned { listTop = it.positionInRoot().y.roundToInt() + page.value }

    fun holds(top: Int, height: Int): Boolean = drawn?.let { top <= it.last && top + height >= it.first } ?: true
}

/** An item of the list of [near], in a layer of its own so the others do not draw again when it comes near. */
@Composable
internal fun Modifier.drawnWhen(near: NearScreen): Modifier {
    val place = remember { ItemPlace() }
    val holds by remember(near) { derivedStateOf { near.holds(place.top, place.height) } }
    return onPlaced {
        place.top = it.positionInParent().y.roundToInt()
        place.height = it.size.height
    }.graphicsLayer().drawWithContent { if (holds) drawContent() }
}

private class ItemPlace {
    var top by mutableIntStateOf(0)
    var height by mutableIntStateOf(0)
}
