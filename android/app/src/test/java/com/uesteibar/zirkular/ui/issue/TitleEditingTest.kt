package com.uesteibar.zirkular.ui.issue

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleEditingTest {

    @Test
    fun `new lines become spaces`() {
        assertEquals("One two three", normalizeTitleInput("One\ntwo\r\nthree"))
        assertEquals("a b", normalizeTitleInput("a\nb"))
    }

    @Test
    fun `a blank title saves nothing, so the last saved title stays`() {
        assertEquals("Saved title", titleToSave("", "Saved title"))
        assertEquals("Saved title", titleToSave("   \n  ", "Saved title"))
    }

    @Test
    fun `a title is saved trimmed and on one line`() {
        assertEquals("A new\ntitle".replace("\n", " "), titleToSave("  A new\ntitle  ", "Old title"))
        assertEquals("A new title", titleToSave("  A new title  ", "Old title"))
    }

    @Test
    fun `the last saved title comes back on blur of an empty title`() {
        assertEquals("Saved title", titleAfterBlur("", "Saved title"))
        assertEquals("Saved title", titleAfterBlur("   ", "Saved title"))
        assertEquals("What was typed", titleAfterBlur("What was typed", "Saved title"))
    }
}
