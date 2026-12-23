package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private fun doc(src: String) = EditorDoc.parse(src)

class EditorOpsTest {
    private fun slash(src: String, caret: Int, cmd: SlashCommand, block: Int = 0): Pair<String, Edit> {
        val d = doc(src)
        val t = triggerIn(d.blocks[block], caret)!!
        val e = EditorOps.slash(d, block, caret, t, cmd)
        return e.doc.toMarkdown() to e
    }

    @Test
    fun `slash commands turn the line into each block`() {
        assertEquals("## ", slash("/", 1, SlashCommand.Heading).first)
        assertEquals("- [ ] &nbsp;", slash("/", 1, SlashCommand.Checklist).first)
        assertEquals("> ", slash("/", 1, SlashCommand.Quote).first)
        assertEquals("```\n\n```", slash("/", 1, SlashCommand.CodeBlock).first)
    }

    @Test
    fun `a slash after text keeps the text and drops the command word`() {
        val (md, e) = slash("title /hea", 10, SlashCommand.Heading)
        assertEquals("## title ", md)
        assertEquals(6, e.caret)
    }

    @Test
    fun `divider puts a rule here and leaves a paragraph to type in`() {
        val (md, e) = slash("/", 1, SlashCommand.Divider)
        assertEquals("---", md)
        assertEquals(1, e.focus)
        assertEquals(2, e.doc.blocks.size)

        val (md2, e2) = slash("one\n\ntwo /", 5, SlashCommand.Divider, block = 1)
        assertEquals("one\n\ntwo \n\n---", md2)
        assertEquals(3, e2.focus)
    }

    @Test
    fun `enter splits a block and continues a list, and leaves it when the item is empty`() {
        val e = EditorOps.enter(doc("- ab"), 0, 1)
        assertEquals("- a\n- b", e.doc.toMarkdown())
        assertEquals(1, e.focus)
        assertEquals(0, e.caret)

        val out = EditorOps.enter(doc("- a\n- "), 1, 0)
        assertEquals(BlockKind.Paragraph, out.doc.blocks[1].kind)
        assertEquals("- a", out.doc.toMarkdown().trim())
    }

    @Test
    fun `enter in a heading leaves a paragraph after it`() {
        val e = EditorOps.enter(doc("## Title"), 0, 5)
        assertEquals(listOf(BlockKind.Heading, BlockKind.Paragraph), e.doc.blocks.map { it.kind })
    }

    @Test
    fun `enter in code adds a line, and on an empty last line leaves the block`() {
        val inside = EditorOps.enter(doc("```\nab\n```"), 0, 1)
        assertEquals("```\na\nb\n```", inside.doc.toMarkdown())
        val again = EditorOps.enter(EditorOps.enter(doc("```\nab\n```"), 0, 2).doc, 0, 3)
        assertEquals(listOf(BlockKind.Code, BlockKind.Paragraph), again.doc.blocks.map { it.kind })
        assertEquals("ab", again.doc.blocks[0].text)
    }

    @Test
    fun `enter never splits an atom`() {
        val e = EditorOps.enter(doc("hi @{m_abc} there"), 0, 9)
        assertEquals("hi @{m_abc}", e.doc.blocks[0].text.trimEnd())
        assertEquals(" there", e.doc.blocks[1].text)
    }

    @Test
    fun `backspace at the start of a list item makes it a paragraph, then joins the one before`() {
        val first = EditorOps.backspaceAtStart(doc("- a"), 0)!!
        assertEquals(BlockKind.Paragraph, first.doc.blocks[0].kind)
        val joined = EditorOps.backspaceAtStart(doc("one\n\ntwo"), 1)!!
        assertEquals("onetwo", joined.doc.toMarkdown())
        assertEquals(3, joined.caret)
        assertNull(EditorOps.backspaceAtStart(doc("one"), 0))
    }

    @Test
    fun `backspace after a divider removes the divider`() {
        val e = EditorOps.backspaceAtStart(doc("a\n\n---\n\nb"), 2)!!
        assertEquals("a\n\nb", e.doc.toMarkdown())
    }

    @Test
    fun `toggling a kind twice goes back to a paragraph`() {
        val once = EditorOps.toggle(doc("a"), 0, BlockKind.Bullet)
        assertEquals("- a", once.doc.toMarkdown())
        assertEquals("a", EditorOps.toggle(once.doc, 0, BlockKind.Bullet).doc.toMarkdown())
    }

    @Test
    fun `typing the space of a Markdown shortcut turns the block into it`() {
        val typed = EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "## x")))
        assertEquals("## x", EditorOps.shortcut(typed, 0, 3)?.doc?.toMarkdown())
        assertEquals(2, EditorOps.shortcut(typed, 0, 3)!!.doc.blocks[0].level)
        assertEquals(BlockKind.Bullet, EditorOps.shortcut(EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "- "))), 0, 2)?.doc?.blocks?.get(0)?.kind)
        assertEquals(BlockKind.Numbered, EditorOps.shortcut(EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "1. "))), 0, 3)!!.doc.blocks[0].kind)
        assertEquals(BlockKind.Quote, EditorOps.shortcut(EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "> hi"))), 0, 2)!!.doc.blocks[0].kind)
        assertNull(EditorOps.shortcut(EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "a - b"))), 0, 4))
        assertNull(EditorOps.shortcut(EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "- b"))), 0, 3))
    }

    @Test
    fun `typing a checkbox at the start of a bullet makes a checklist item`() {
        val d = EditorDoc(listOf(EditorBlock(BlockKind.Bullet, "[x] done")))
        val e = EditorOps.shortcut(d, 0, 4)!!
        assertEquals("- [x] done", e.doc.toMarkdown())
        assertEquals(BlockKind.Task, e.doc.blocks[0].kind)
    }

    @Test
    fun `a mention goes in as its token and a space`() {
        val (text, caret) = EditorOps.mention("hi @an", 6, Trigger(TriggerKind.Mention, "an", 3), "@{m_1}")
        assertEquals("hi @{m_1} ", text)
        assertEquals(10, caret)
    }

    @Test
    fun `bold wraps the selection and unwraps it`() {
        val (text, s, e) = EditorOps.toggleMarker("make bold now", 5, 9, "**")
        assertEquals("make **bold** now", text)
        assertEquals(7 to 11, s to e)
        assertEquals("make bold now", EditorOps.toggleMarker(text, s, e, "**").first)
        assertEquals("a****b".length, EditorOps.toggleMarker("ab", 1, 1, "**").first.length)
    }

    @Test
    fun `a paragraph holding only one of our pictures is a picture`() {
        assertEquals("a_0123456789ab", EditorBlock(BlockKind.Paragraph, "![x](/api/files/a_0123456789ab/x.png)").picture())
        assertNull(EditorBlock(BlockKind.Paragraph, "text ![x](/api/files/a_0123456789ab/x.png)").picture())
    }
}
