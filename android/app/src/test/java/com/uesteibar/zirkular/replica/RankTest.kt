package com.uesteibar.zirkular.replica

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/rank.test.ts, with the same fixtures. */
class RankTest {
    private fun issue(key: String, rank: String) = newIssue(key = key, rank = rank)

    // between

    @Test
    fun `goes before the first and after the last rank`() {
        val middle = between(null, null)
        assertTrue(between(null, middle) < middle)
        assertTrue(between(middle, null) > middle)
    }

    @Test
    fun `finds room between ranks that are close`() {
        val pairs = listOf("V" to "W", "V" to "V1", "V" to "VV", "1" to "2", "Vz" to "W", "zzz" to "zzzz1", "1" to "10001")
        for ((lower, upper) in pairs) {
            val rank = between(lower, upper)
            assertTrue("$lower < $rank < $upper", lower < rank && rank < upper)
            assertFalse(rank.endsWith('0'))
        }
    }

    @Test
    fun `keeps finding room when one gap is split again and again`() {
        var lower = "V"
        val upper = "W"
        repeat(40) {
            val rank = between(lower, upper)
            assertTrue(lower < rank && rank < upper)
            lower = rank
        }
    }

    // rankFor

    private val column = listOf(issue("A", "D"), issue("B", "M"), issue("C", "V"))

    @Test
    fun `puts an issue above the neighbor it is dropped before`() {
        val rank = rankFor(column, Placement(before = "B"), "Z")!!
        assertTrue(rank > "D" && rank < "M")
    }

    @Test
    fun `puts an issue below the neighbor it is dropped after, also at the end`() {
        assertTrue(rankFor(column, Placement(after = "C"), "F")!! > "V")
        val rank = rankFor(column, Placement(after = "A"), "Z")!!
        assertTrue(rank > "D" && rank < "M")
    }

    @Test
    fun `goes first with no neighbor`() {
        assertTrue(rankFor(column, Placement(), "Z")!! < "D")
    }

    @Test
    fun `stays between two neighbors that are not adjacent`() {
        val rank = rankFor(column, Placement(after = "A", before = "C"), "Z")!!
        assertTrue(rank > "D" && rank < "V")
    }

    @Test
    fun `is null when the issue already sits there`() {
        assertNull(rankFor(column, Placement(before = "C", after = "A"), "N"))
        assertNull(rankFor(column, Placement(before = "B"), "F"))
    }

    @Test
    fun `is null when a neighbor is not in the column`() {
        assertNull(rankFor(column, Placement(before = "X"), "Z"))
    }
}
