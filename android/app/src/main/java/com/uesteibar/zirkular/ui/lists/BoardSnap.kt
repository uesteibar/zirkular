package com.uesteibar.zirkular.ui.lists

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.lazy.LazyListState
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val BOARD_LEFT_GUTTER_DP = 16f
internal const val BOARD_PEEK_RESERVE_DP = 32f
internal const val BOARD_COL_GAP_DP = 8f
internal const val BOARD_COL_MIN_DP = 220f
internal const val BOARD_COL_MAX_DP = 360f
internal const val BOARD_TABLET_BREAKPOINT_DP = 600f
internal const val BOARD_DRAG_THRESHOLD_FRACTION = 0.28f
internal const val BOARD_CANCEL_DRAG_FRACTION = 0.15f
internal const val BOARD_FLING_VELOCITY_THRESHOLD_DP = 260f

/**
 * Width of one board column in dp:
 * - On phones (< 600 dp): `viewportWidth - 16 dp (left gutter) - 32 dp`, so with an 8 dp gap
 *   exactly ~24 dp of the next column peeks on the right (and on the last column ~24 dp of the
 *   previous column peeks on the left).
 * - On tablets (>= 600 dp): capped at [BOARD_COL_MAX_DP] (360 dp) so several columns fit side by
 *   side while paging still snaps per column.
 */
fun computeBoardColumnWidthDp(viewportWidthDp: Float): Float {
    if (viewportWidthDp >= BOARD_TABLET_BREAKPOINT_DP) return BOARD_COL_MAX_DP
    return (viewportWidthDp - BOARD_LEFT_GUTTER_DP - BOARD_PEEK_RESERVE_DP).coerceAtLeast(BOARD_COL_MIN_DP)
}

/** Total horizontal content width of [columnCount] equal-width columns including both gutters. */
fun boardContentWidthPx(
    columnCount: Int,
    colWidthPx: Float,
    gapPx: Float,
    gutterPx: Float,
): Float {
    if (columnCount <= 0) return 0f
    return gutterPx * 2f + columnCount * colWidthPx + (columnCount - 1).coerceAtLeast(0) * gapPx
}

/** Maximum horizontal scroll offset in px for a [LazyRow] holding [columnCount] equal columns. */
fun boardMaxScrollPx(
    columnCount: Int,
    colWidthPx: Float,
    gapPx: Float,
    gutterPx: Float,
    viewportWidthPx: Float,
): Float {
    val contentWidth = boardContentWidthPx(columnCount, colWidthPx, gapPx, gutterPx)
    return (contentWidth - viewportWidthPx).coerceAtLeast(0f)
}

/**
 * Exact resting scroll offset (in px) for [columnIndex].
 * Columns `0 .. columnCount - 2` align flush with the left gutter; the last column clamps at
 * [maxScrollPx], which aligns it with the right gutter so the previous column peeks on the left.
 */
fun columnTargetScrollPx(
    columnIndex: Int,
    pageStepPx: Float,
    maxScrollPx: Float,
): Float {
    if (columnIndex <= 0 || pageStepPx <= 0f || maxScrollPx <= 0f) return 0f
    return (columnIndex * pageStepPx).coerceIn(0f, maxScrollPx)
}

/** Exact absolute horizontal scroll position of a uniform-width [LazyRow]. */
fun currentBoardScrollPx(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    pageStepPx: Float,
): Float {
    if (pageStepPx <= 0f) return 0f
    return (firstVisibleItemIndex * pageStepPx + firstVisibleItemScrollOffset).coerceAtLeast(0f)
}

/** Column index whose resting scroll position is closest to [currentScrollPx]. */
fun nearestColumnForScroll(
    currentScrollPx: Float,
    columnCount: Int,
    pageStepPx: Float,
    maxScrollPx: Float,
): Int {
    if (columnCount <= 1 || pageStepPx <= 0f) return 0
    // If scrolled right to the end of the row (within 1px), prefer the last reachable column.
    var bestIdx = 0
    var bestDist = Float.POSITIVE_INFINITY
    for (i in 0 until columnCount) {
        val target = columnTargetScrollPx(i, pageStepPx, maxScrollPx)
        val dist = abs(currentScrollPx - target)
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = i
        }
    }
    return bestIdx
}

/**
 * Computes the single-page snap target column on drag/fling release:
 * - Never moves more than 1 column from [anchorColumn] (even on a very fast fling).
 * - A clear fling in the opposite direction of a partial drag cancels the drag back to
 *   [anchorColumn] rather than overshooting to the other side.
 * - A slow drag past [dragDistanceFraction] of a column advances/retreats by 1 column;
 *   smaller drags settle back to [anchorColumn].
 */
fun computeSnapTargetColumn(
    anchorColumn: Int,
    currentScrollPx: Float,
    velocityPxPerSec: Float,
    columnCount: Int,
    pageStepPx: Float,
    maxScrollPx: Float,
    flingVelocityThresholdPx: Float,
    dragDistanceFraction: Float = BOARD_DRAG_THRESHOLD_FRACTION,
): Int {
    if (columnCount <= 1 || pageStepPx <= 0f) return 0
    val safeAnchor = anchorColumn.coerceIn(0, columnCount - 1)
    val anchorScrollPx = columnTargetScrollPx(safeAnchor, pageStepPx, maxScrollPx)
    val deltaPx = currentScrollPx - anchorScrollPx

    val rawTarget = when {
        velocityPxPerSec >= flingVelocityThresholdPx -> {
            if (deltaPx < -pageStepPx * BOARD_CANCEL_DRAG_FRACTION) safeAnchor else safeAnchor + 1
        }
        velocityPxPerSec <= -flingVelocityThresholdPx -> {
            if (deltaPx > pageStepPx * BOARD_CANCEL_DRAG_FRACTION) safeAnchor else safeAnchor - 1
        }
        deltaPx >= pageStepPx * dragDistanceFraction -> safeAnchor + 1
        deltaPx <= -pageStepPx * dragDistanceFraction -> safeAnchor - 1
        else -> safeAnchor
    }
    return rawTarget.coerceIn(0, columnCount - 1)
}

/** Calm, short settle duration (160–240 ms) scaled by remaining distance, no overshoot. */
fun boardSettleDurationMs(distancePx: Float, pageStepPx: Float): Int {
    if (pageStepPx <= 0f) return 180
    val fraction = (abs(distancePx) / pageStepPx).coerceIn(0f, 1.25f)
    return (160f + fraction * 80f).roundToInt().coerceIn(160, 240)
}

/**
 * Custom [FlingBehavior] for [ProjectBoard]'s horizontal [LazyRow]: moves at most one column per
 * swipe/fling and settles with a calm, short ease ([FastOutSlowInEasing], zero overshoot).
 */
internal class BoardColumnSnapFlingBehavior(
    private val listState: LazyListState,
    private val getAnchorColumn: () -> Int,
    private val getColumnCount: () -> Int,
    private val getPageStepPx: () -> Float,
    private val getMaxScrollPx: () -> Float,
    private val flingVelocityThresholdPx: Float,
    private val onTargetChosen: (Int) -> Unit,
) : FlingBehavior {

    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val columnCount = getColumnCount()
        val pageStepPx = getPageStepPx()
        val maxScrollPx = getMaxScrollPx()
        if (columnCount <= 1 || pageStepPx <= 0f) return 0f

        val currentScrollPx = currentBoardScrollPx(
            listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset,
            pageStepPx,
        )
        val targetCol = computeSnapTargetColumn(
            anchorColumn = getAnchorColumn(),
            currentScrollPx = currentScrollPx,
            velocityPxPerSec = initialVelocity,
            columnCount = columnCount,
            pageStepPx = pageStepPx,
            maxScrollPx = maxScrollPx,
            flingVelocityThresholdPx = flingVelocityThresholdPx,
        )
        onTargetChosen(targetCol)

        val targetScrollPx = columnTargetScrollPx(targetCol, pageStepPx, maxScrollPx)
        val remainingPx = targetScrollPx - currentScrollPx
        if (abs(remainingPx) < 0.5f) return 0f

        val durationMs = boardSettleDurationMs(remainingPx, pageStepPx)
        var previous = 0f
        animate(
            initialValue = 0f,
            targetValue = remainingPx,
            animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        ) { value, _ ->
            val delta = value - previous
            previous = value
            scrollBy(delta)
        }
        return 0f
    }
}
