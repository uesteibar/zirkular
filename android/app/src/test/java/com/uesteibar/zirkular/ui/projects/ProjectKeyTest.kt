package com.uesteibar.zirkular.ui.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `web/src/shell/projectKey.test.ts` plus key message validation. */
class ProjectKeyTest {
    @Test
    fun suggestKeyUsesInitialsForMultiWordAndFirstThreeForSingleWord() {
        assertEquals("ZIR", suggestKey("Zirkular"))
        assertEquals("MAT", suggestKey("Mobile App Team"))
        assertEquals("", suggestKey("  "))
        assertEquals("A", suggestKey("A"))
    }

    @Test
    fun cleanKeyKeepsLettersOnlyUppercaseUpToFive() {
        assertEquals("ABCDE", cleanKey("ab-c1d e f"))
        assertEquals("", cleanKey("12345"))
    }

    @Test
    fun validKeyNeedsTwoToFiveLetters() {
        assertFalse(validKey(""))
        assertFalse(validKey("A"))
        assertTrue(validKey("AB"))
        assertTrue(validKey("ABCDE"))
        assertFalse(validKey("ABCDEF"))
    }

    @Test
    fun keyNoteAndErrorFollowWebCopy() {
        assertEquals(
            "2 to 5 letters. Issues are numbered from it (KEY-1). It cannot be changed later.",
            projectKeyNote(""),
        )
        assertEquals(
            "2 to 5 letters. Issues are numbered from it (ZIR-1). It cannot be changed later.",
            projectKeyNote("ZIR"),
        )
        assertNull(projectKeyError("", null))
        assertNull(projectKeyError("Zirkular", null))
        assertEquals(
            "2 to 5 letters. Issues are numbered from it (A-1). It cannot be changed later.",
            projectKeyError("Alpha", "A"),
        )
        assertEquals(
            "2 to 5 letters. Issues are numbered from it (KEY-1). It cannot be changed later.",
            projectKeyError("123", null),
        )
    }
}
