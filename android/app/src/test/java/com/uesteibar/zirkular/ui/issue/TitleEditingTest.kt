package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.text.TextField
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TitleEditingTest {
    private val written = mutableListOf<String>()

    private fun TestScope.titleField() =
        TextField("Saved title", this, write = { written += it; true }, onFailure = {})

    @Test
    fun `new lines become spaces`() {
        assertEquals("One two three", normalizeTitleInput("One\ntwo\r\nthree"))
        assertEquals("a b", normalizeTitleInput("a\nb"))
    }

    @Test
    fun `a blank title saves nothing, and the saved one comes back on leaving`() = runTest {
        val field = titleField()
        val editor = TitleEditor(field)
        editor.focusChanged(true)
        editor.type("   \n  ")
        advanceUntilIdle()
        editor.focusChanged(false)
        advanceUntilIdle()
        assertEquals("Saved title", editor.text)
        assertEquals(emptyList<String>(), written)
    }

    @Test
    fun `a title is saved trimmed and on one line`() = runTest {
        val editor = TitleEditor(titleField())
        editor.focusChanged(true)
        editor.type("  A new\ntitle  ")
        assertEquals("  A new title  ", editor.text)
        advanceUntilIdle()
        assertEquals(listOf("A new title"), written)
    }
}
