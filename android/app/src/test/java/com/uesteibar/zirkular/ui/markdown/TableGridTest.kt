package com.uesteibar.zirkular.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which cells of a big table are drawn. */
class TableGridTest {
    /** Rows at 0, 11, 32 and 43, and columns at 0, 50 and 150. */
    private val grid = TableGrid(widths = listOf(50, 100, 30), heights = listOf(10, 20, 10, 10), rule = 1)

    @Test
    fun `a table is as big as its columns, its rows and the lines between them`() {
        assertEquals(180, grid.width)
        assertEquals(53, grid.height)
    }

    @Test
    fun `the rows and columns that reach into a part of the table are found`() {
        assertEquals(0..0, grid.rowsIn(0, 10))
        assertEquals(1..2, grid.rowsIn(15, 35))
        assertEquals(1..1, grid.rowsIn(12, 13))
        assertEquals(0..3, grid.rowsIn(-100, 1000))
        assertEquals(1..1, grid.columnsIn(60, 149))
        assertEquals(1..2, grid.columnsIn(149, 151))
    }

    @Test
    fun `a part that is above or below the table has no rows`() {
        assertEquals(emptyList<Int>(), grid.rowsIn(-50, 0).toList())
        assertEquals(emptyList<Int>(), grid.rowsIn(53, 90).toList())
    }

    @Test
    fun `the cells in view are drawn in reading order, with those that must always be`() {
        val view = TableView(rows = 1..2, columns = 0..1)
        assertEquals(listOf(3, 4, 6, 7), view.cells(rows = 4, columns = 3, always = emptySet()))
        assertEquals(listOf(2, 3, 4, 6, 7, 11), view.cells(rows = 4, columns = 3, always = setOf(11, 2, 4)))
    }

    @Test
    fun `a view that is larger than the table stops at its edges`() {
        val view = TableView(rows = 0..20, columns = 0..20)
        assertEquals(listOf(0, 1, 2, 3), view.cells(rows = 2, columns = 2, always = emptySet()))
    }
}
