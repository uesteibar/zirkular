@file:OptIn(ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.projects

import androidx.compose.ui.text.TextRange
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.WriteHarness
import com.uesteibar.zirkular.replica.logged
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.LEAD
import com.uesteibar.zirkular.ui.inbox.writtenMarkdown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val STORED = "The **new** editor, see [the plan](https://example.com/plan).\\n\\n* one\\n* two"
private const val REFUSAL = "description must have at most 1000 characters"

/** What the sheet holds, with the editor it is written in: the text changes only when something is written. */
private class Sheet(scope: TestScope, stored: String) {
    var value = stored
    val editor = EditorState(stored, scope)

    init {
        editor.onChange = { value = writtenMarkdown(editor) }
    }

    /** The caret goes to the end of the last block, and [text] is typed there. */
    fun append(text: String) = change { it + text }

    fun change(to: (String) -> String) {
        val block = editor.doc.blocks.last()
        val field = editor.field(block)
        editor.focusChanged(block.id, true)
        field.edit {
            val next = LEAD + to(block.text)
            replace(0, length, next)
            selection = TextRange(next.length)
        }
        editor.fieldChanged(block.id)
    }
}

class EpicDescriptionTest {
    private fun TestScope.harness() =
        WriteHarness(this, listOf(logged(1, Kind.EPIC_CREATED, null, """{"id":"e1","project_id":"p1","name":"Editor","description":"$STORED"}""")))

    private fun WriteHarness.epic() = view.epics.getValue("e1")

    @Test
    fun `opening a description and saving it untouched writes nothing, whatever its marks`() = runTest {
        val h = harness()
        val sheet = Sheet(this, h.epic().description)
        val block = sheet.editor.doc.blocks.last()
        sheet.editor.field(block)
        sheet.editor.focusChanged(block.id, true)
        sheet.editor.fieldChanged(block.id)
        sheet.editor.focusChanged(block.id, false)
        val actions = ProjectActions(h.writes, ZkToastState(backgroundScope), backgroundScope)
        actions.describeEpic(h.epic(), sheet.value)
        runCurrent()
        assertEquals(emptyList<String>(), h.sent)
    }

    @Test
    fun `a changed description is sent as Markdown, and an emptied one as nothing`() = runTest {
        val h = harness()
        val actions = ProjectActions(h.writes, ZkToastState(backgroundScope), backgroundScope)
        val sheet = Sheet(this, h.epic().description)
        sheet.append(" and **three**")
        actions.describeEpic(h.epic(), sheet.value)
        runCurrent()
        assertEquals(1, h.sent.size)
        assertTrue(h.sent.single(), h.sent.single().contains("[the plan](https://example.com/plan)"))
        assertTrue(h.sent.single(), h.sent.single().contains("two and **three**"))
        val list = Sheet(this, "- a")
        list.change { "" }
        assertEquals("", list.value)
    }

    @Test
    fun `the limit is the server's, in characters of the trimmed Markdown, and refuses in its words`() = runTest {
        val h = harness()
        val toasts = ZkToastState(backgroundScope)
        val actions = ProjectActions(h.writes, toasts, backgroundScope)
        assertTrue(actions.takesDescription(" " + "😀".repeat(1000) + "\n"))
        assertTrue(toasts.toasts.isEmpty())
        assertFalse(actions.takesDescription("**" + "x".repeat(997) + "**"))
        assertEquals(listOf(REFUSAL), toasts.toasts.map { it.message })
        assertEquals(emptyList<String>(), h.sent)
    }
}
