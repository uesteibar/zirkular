package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TriggersTest {
    @Test
    fun `the word before the caret opens a mention or a command`() {
        assertEquals(Trigger(TriggerKind.Mention, "", 1), triggerAt("hi @"))
        assertEquals(Trigger(TriggerKind.Mention, "an-e", 5), triggerAt("@an-e"))
        assertEquals(Trigger(TriggerKind.Slash, "he", 3), triggerAt("text /he"))
        assertEquals(Trigger(TriggerKind.Slash, "", 1), triggerAt("/"))
    }

    @Test
    fun `a sign inside a word or a path does not open anything`() {
        assertNull(triggerAt("mail me@host"))
        assertNull(triggerAt("a/b"))
        assertNull(triggerAt("see /api/files"))
        assertNull(triggerAt("@ane done"))
    }

    @Test
    fun `no menu inside code, and an atom before the caret is not typing`() {
        assertNull(triggerIn(EditorBlock(BlockKind.Code, "x @"), 3))
        assertEquals(Trigger(TriggerKind.Mention, "", 1), triggerIn(EditorBlock(BlockKind.Paragraph, "@{m_1} @"), 8))
        assertNull(triggerIn(EditorBlock(BlockKind.Paragraph, "@{m_1}"), 6))
    }

    @Test
    fun `slash commands are those of the web, narrowed by what is typed`() {
        assertEquals(listOf("Heading", "Checklist", "Code block", "Quote", "Divider"), slashCommands("").map { it.label })
        assertEquals(listOf(SlashCommand.CodeBlock), slashCommands("cod"))
        assertEquals(listOf(SlashCommand.Heading, SlashCommand.Checklist), slashCommands("h"))
    }
}
