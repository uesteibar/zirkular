package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.SavedCaret
import com.uesteibar.zirkular.ui.newissue.DraftProperty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerFocusTest {

    @Test
    fun searchablePickerSavesAndRestoresFocusOnClose() {
        val opened = onPickerOpened(PickerFocusState<String>(), currentFocus = "description@7", pickerHasSearchField = true)
        assertEquals("description@7", opened.saved)
        assertEquals("description@7", opened.held)

        // While the picker search field has focus, live focus on the host screen is null.
        val closed = onPickerClosed(opened, currentFocus = null)
        assertEquals("description@7", closed.restore)
        assertNull(closed.state.saved)
        assertEquals("description@7", closed.state.held)

        // Once the editor receives focus again, held clears.
        val settled = onFocusSettled(closed.state, pickerOpen = false, hasLiveFocus = true)
        assertNull(settled.held)
    }

    @Test
    fun nonSearchablePickerNeverTakesOrRestoresFocus() {
        val opened = onPickerOpened(PickerFocusState<String>(), currentFocus = "description@7", pickerHasSearchField = false)
        assertNull(opened.saved)
        assertEquals("description@7", opened.held)

        // Editor kept focus the whole time Complexity was open.
        val closed = onPickerClosed(opened, currentFocus = "description@7")
        assertNull(closed.restore)
        assertNull(closed.state.saved)
        assertNull(closed.state.held)
    }

    @Test
    fun openingPickerWithNothingFocusedRestoresNothing() {
        val opened = onPickerOpened(PickerFocusState<String>(), currentFocus = null, pickerHasSearchField = true)
        assertNull(opened.saved)
        assertNull(opened.held)

        val closed = onPickerClosed(opened, currentFocus = null)
        assertNull(closed.restore)
        assertNull(closed.state.held)
    }

    @Test
    fun rapidPickerSwitchPreservesOriginalOwner() {
        val first = onPickerOpened(PickerFocusState<String>(), currentFocus = "title", pickerHasSearchField = true)
        val afterFirstClose = onPickerClosed(first, currentFocus = null)
        // Next picker tapped before focus restoration finishes settling (currentFocus still null).
        val second = onPickerOpened(afterFirstClose.state, currentFocus = null, pickerHasSearchField = true)
        assertEquals("title", second.saved)
        assertEquals("title", second.held)

        val afterSecondClose = onPickerClosed(second, currentFocus = null)
        assertEquals("title", afterSecondClose.restore)
    }

    @Test
    fun heldStaysActiveWhilePickerRemainsOpen() {
        val opened = onPickerOpened(PickerFocusState<String>(), currentFocus = "description", pickerHasSearchField = true)
        val unchanged = onFocusSettled(opened, pickerOpen = true, hasLiveFocus = true)
        assertEquals("description", unchanged.held)
    }

    @Test
    fun complexityIsOnlyPickerWithoutSearchField() {
        assertFalse(Property.Complexity.hasSearchField)
        for (p in Property.entries) {
            if (p != Property.Complexity) assertTrue("$p should have a search field", p.hasSearchField)
        }
        assertFalse(DraftProperty.Complexity.hasSearchField)
        for (p in DraftProperty.entries) {
            if (p != DraftProperty.Complexity) assertTrue("$p should have a search field", p.hasSearchField)
        }
    }

    @Test
    fun editorCaptureAndRestoreCaretPreservesBlockAndOffset() {
        val editor = EditorState("First line\n\nSecond line", CoroutineScope(Dispatchers.Unconfined))
        val second = editor.doc.blocks[1]
        val field = editor.field(second)
        // Put caret at offset 6 ("Second| line") accounting for FIELD_LEAD.
        field.edit { selection = androidx.compose.ui.text.TextRange(1 + 6) }
        editor.focusChanged(second.id, focused = true)

        val saved = editor.captureCaret()
        assertEquals(SavedCaret(second.id, 6), saved)

        // Focus moves away (picker search field).
        editor.focusChanged(second.id, focused = false)
        assertNull(editor.captureCaret())

        // Picker closes and restores caret.
        editor.restoreCaret(saved!!)
        assertEquals(second.id, editor.focusRequest?.blockId)
        assertEquals(6, editor.focusRequest?.caret)
    }

    @Test
    fun editorRestoreCaretFallsBackToEndWhenBlockMissing() {
        val editor = EditorState("Only block", CoroutineScope(Dispatchers.Unconfined))
        editor.restoreCaret(SavedCaret(blockId = 99999L, caret = 3))
        assertEquals(editor.doc.blocks.last().id, editor.focusRequest?.blockId)
        assertEquals("Only block".length, editor.focusRequest?.caret)
    }
}
