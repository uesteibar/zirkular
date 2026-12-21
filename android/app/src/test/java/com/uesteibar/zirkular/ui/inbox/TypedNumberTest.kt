package com.uesteibar.zirkular.ui.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TypedNumberTest {
    private val min = 100.0
    private val max = 1000.0
    private val step = 50.0

    private fun commitFrom(n: Double, hi: Double) = commitRange(n, hi, min, max, step).first

    @Test
    fun aNumberIsParsedOnlyOnceTheTextIsOne() {
        assertEquals(1500.0, parseTypedNumber("1,500")!!, 0.0)
        assertEquals(12.5, parseTypedNumber("12.5")!!, 0.0)
        assertNull(parseTypedNumber(""))
        assertNull(parseTypedNumber("-"))
    }

    @Test
    fun typingOneHundredFiftyCommitsEveryKeystrokeAndNeverRewritesTheText() {
        var value = 500.0
        var shown = "500"
        for (typed in listOf("1", "15", "150")) {
            val committed = commitFrom(parseTypedNumber(typed)!!, hi = 800.0)
            val before = value
            value = committed
            shown = typedTextToShow(typed, before, value, "fallback") { n -> commitFrom(n, 800.0) }
            assertEquals(typed, shown)
        }
        assertEquals(150.0, value, 0.0)
    }

    @Test
    fun partialEntriesCommitTheNearestValidStep() {
        assertEquals(100.0, commitFrom(1.0, 800.0), 0.0)
        assertEquals(100.0, commitFrom(15.0, 800.0), 0.0)
        assertEquals(150.0, commitFrom(150.0, 800.0), 0.0)
    }

    @Test
    fun aValueOffTheStepSnapsToTheNearestStep() {
        assertEquals(200.0, commitFrom(175.0, 800.0), 0.0)
        assertEquals(200.0, commitNumber(175.0, min, max, step), 0.0)
        assertEquals(1000.0, commitNumber(5000.0, min, max, step), 0.0)
    }

    @Test
    fun aFromPastTheToStopsAtTheTo() {
        assertEquals(500.0 to 500.0, commitRange(900.0, 500.0, min, max, step))
    }

    @Test
    fun anUnparseableTextStaysWhileNothingElseMovedTheValue() {
        assertEquals("", typedTextToShow("", 500.0, 500.0, "500") { it })
        assertEquals("500", typedTextToShow("", 500.0, 600.0, "500") { it })
    }

    @Test
    fun anExternalChangeWinsOverTheTypedText() {
        // "150" was typed, then the slider moved the value to 700.
        assertEquals("700", typedTextToShow("150", 150.0, 700.0, "700") { n -> commitFrom(n, 800.0) })
    }
}
