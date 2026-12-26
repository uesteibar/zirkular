package com.uesteibar.zirkular.ui.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardSnapTest {

    @Test
    fun `phone column width leaves 16dp left gutter and 24dp next-column peek`() {
        val viewport = 411f // Pixel 7 width in dp
        val colWidth = computeBoardColumnWidthDp(viewport)
        assertEquals(viewport - 16f - 32f, colWidth, 0.01f)
        // Left gutter (16) + column (363) + gap (8) = 387 -> 411 - 387 = 24dp peek on right!
        val rightPeek = viewport - (BOARD_LEFT_GUTTER_DP + colWidth + BOARD_COL_GAP_DP)
        assertEquals(24f, rightPeek, 0.01f)

        // Last column clamps to maxScroll, leaving 24dp of previous column peeking on the left!
        val pageStep = colWidth + BOARD_COL_GAP_DP
        val maxScroll = boardMaxScrollPx(5, colWidth, BOARD_COL_GAP_DP, BOARD_LEFT_GUTTER_DP, viewport)
        val lastLeftEdge = BOARD_LEFT_GUTTER_DP + 4 * pageStep - maxScroll
        val prevRightEdge = lastLeftEdge - BOARD_COL_GAP_DP
        assertEquals(24f, prevRightEdge, 0.01f)
    }

    @Test
    fun `tablet keeps max column width so multiple columns fit`() {
        assertEquals(360f, computeBoardColumnWidthDp(840f), 0.01f)
        assertEquals(360f, computeBoardColumnWidthDp(600f), 0.01f)
        assertEquals(220f, computeBoardColumnWidthDp(250f), 0.01f)
    }

    @Test
    fun `fast fling moves at most one column and never skips`() {
        val step = 371f
        val maxScroll = 1468f
        val threshold = 260f

        // Huge forward fling from column 0, even if finger dragged past 1.4 columns already
        assertEquals(
            1,
            computeSnapTargetColumn(
                anchorColumn = 0,
                currentScrollPx = step * 1.4f,
                velocityPxPerSec = 9000f,
                columnCount = 5,
                pageStepPx = step,
                maxScrollPx = maxScroll,
                flingVelocityThresholdPx = threshold,
            ),
        )
        // Huge backward fling from column 3 never skips past column 2
        assertEquals(
            2,
            computeSnapTargetColumn(
                anchorColumn = 3,
                currentScrollPx = step * 1.5f,
                velocityPxPerSec = -9000f,
                columnCount = 5,
                pageStepPx = step,
                maxScrollPx = maxScroll,
                flingVelocityThresholdPx = threshold,
            ),
        )
        // Clamps cleanly at boundaries 0 and lastIndex
        assertEquals(0, computeSnapTargetColumn(0, 0f, -2000f, 5, step, maxScroll, threshold))
        assertEquals(4, computeSnapTargetColumn(4, maxScroll, 2000f, 5, step, maxScroll, threshold))
    }

    @Test
    fun `slow drag snaps forward or back past threshold and settles back below threshold`() {
        val step = 371f
        val maxScroll = 1468f
        val threshold = 260f
        val col1 = columnTargetScrollPx(1, step, maxScroll)

        // Small forward drag (15%) settles back to column 1
        assertEquals(1, computeSnapTargetColumn(1, col1 + step * 0.15f, 0f, 5, step, maxScroll, threshold))
        // Larger forward drag (35%) advances to column 2
        assertEquals(2, computeSnapTargetColumn(1, col1 + step * 0.35f, 0f, 5, step, maxScroll, threshold))
        // Small backward drag (-20%) settles back to column 1
        assertEquals(1, computeSnapTargetColumn(1, col1 - step * 0.20f, 0f, 5, step, maxScroll, threshold))
        // Larger backward drag (-35%) retreats to column 0
        assertEquals(0, computeSnapTargetColumn(1, col1 - step * 0.35f, 0f, 5, step, maxScroll, threshold))
    }

    @Test
    fun `flicking opposite to a partial drag cancels back to anchor instead of overshooting`() {
        val step = 371f
        val maxScroll = 1468f
        val threshold = 260f
        val col2 = columnTargetScrollPx(2, step, maxScroll)

        // Dragged 40% toward column 3, then flicked left -> returns to column 2 (not column 1)
        assertEquals(2, computeSnapTargetColumn(2, col2 + step * 0.40f, -1500f, 5, step, maxScroll, threshold))
        // Dragged 40% toward column 1, then flicked right -> returns to column 2 (not column 3)
        assertEquals(2, computeSnapTargetColumn(2, col2 - step * 0.40f, 1500f, 5, step, maxScroll, threshold))
    }

    @Test
    fun `nearestColumnForScroll identifies each column including clamped last column`() {
        val colWidth = computeBoardColumnWidthDp(411f)
        val step = colWidth + BOARD_COL_GAP_DP
        val maxScroll = boardMaxScrollPx(5, colWidth, BOARD_COL_GAP_DP, BOARD_LEFT_GUTTER_DP, 411f)

        assertEquals(0, nearestColumnForScroll(0f, 5, step, maxScroll))
        assertEquals(1, nearestColumnForScroll(step, 5, step, maxScroll))
        assertEquals(2, nearestColumnForScroll(step * 2f, 5, step, maxScroll))
        assertEquals(3, nearestColumnForScroll(step * 3f, 5, step, maxScroll))
        assertEquals(4, nearestColumnForScroll(maxScroll, 5, step, maxScroll))
    }

    @Test
    fun `settle duration stays calm and short between 160 and 240ms`() {
        val d0 = boardSettleDurationMs(0f, 371f)
        val dHalf = boardSettleDurationMs(185f, 371f)
        val dFull = boardSettleDurationMs(371f, 371f)
        assertTrue(d0 in 160..240)
        assertTrue(dHalf in 160..240)
        assertTrue(dFull in 160..240)
        assertTrue(d0 < dHalf && dHalf < dFull)
    }

    @Test
    fun `ListsUiState remembers current board column per project independently`() {
        val state = ListsUiState()
        assertEquals(null, state.boardColumnFor("p_1"))
        state.selectBoardColumn("p_1", "in_progress")
        state.selectBoardColumn("p_2", "done")
        assertEquals("in_progress", state.boardColumnFor("p_1"))
        assertEquals("done", state.boardColumnFor("p_2"))
    }

    @Test
    fun `a board opens on the remembered column, else the first with an issue shown`() {
        val statuses = listOf("done", "todo")
        assertEquals(1, openingColumn(BOARD_COLUMNS, statuses, remembered = null))
        assertEquals(0, openingColumn(BOARD_COLUMNS, statuses, remembered = "backlog"))
        assertEquals(0, openingColumn(BOARD_COLUMNS, emptyList(), remembered = null))
        // A remembered column that is not on the board now, like a hidden Canceled.
        assertEquals(1, openingColumn(BOARD_COLUMNS, statuses, remembered = "canceled"))
    }
}
