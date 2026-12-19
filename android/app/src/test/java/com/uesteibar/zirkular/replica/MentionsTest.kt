package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Test

/** The cases of web/src/replica/mentions.test.ts. */
class MentionsTest {
    @Test
    fun `finds each key once, in the order it is first written`() {
        assertEquals(listOf("ZIR-2", "ZIR-10", "OPS-7"), issueKeys("After ZIR-2 and ZIR-10, then ZIR-2 again; also OPS-7."))
    }

    @Test
    fun `ignores a key glued to other letters, digits, dashes or underscores`() {
        assertEquals(emptyList<String>(), issueKeys("XZIR-1x ZIR-1-2 _ZIR-3 ZIR-4_ a-ZIR-5 ZIR-6a éZIR-7 ZIR-8é"))
    }

    @Test
    fun `ignores a prefix that is too short or too long, or a dash without a number`() {
        assertEquals(emptyList<String>(), issueKeys("Z-1 ABCDEFGHI-1 ZIR- ZIR-x"))
    }

    @Test
    fun `reads a key at the start and the end of the text and next to punctuation`() {
        assertEquals(listOf("ZIR-1", "ZIR-2", "ZIR-3"), issueKeys("ZIR-1, (ZIR-2) \"ZIR-3\""))
    }

    @Test
    fun `reads a key next to a character outside the basic plane`() {
        assertEquals(listOf("ZIR-1", "ZIR-2"), issueKeys("\uD83D\uDE80ZIR-1 ZIR-2\uD83D\uDE80"))
    }
}
