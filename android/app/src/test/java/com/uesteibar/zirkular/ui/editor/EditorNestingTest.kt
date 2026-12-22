package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Test

private const val NESTED = "- [ ] parent\n  - [ ] child one\n  - [x] child two\n- [ ] next"

private val TEN = (1..9).joinToString("") { "$it. x\n" } + "10. a\n    more"

private fun doc(src: String) = EditorDoc.parse(src)

private fun EditorDoc.typed(i: Int, text: String) = copy(blocks = blocks.mapIndexed { k, b -> if (k == i) b.withText(text) else b })

/** What a list nests stays nested through every edit. */
class EditorNestingTest {
    @Test
    fun `typing in a nested item keeps its indentation`() {
        assertEquals("- [ ] parent\n  - [ ] child 1\n  - [x] child two\n- [ ] next", doc(NESTED).typed(1, "child 1").toMarkdown())
        assertEquals("- a\n    - deep!", doc("- a\n    - deep").typed(1, "deep!").toMarkdown())
        assertEquals("1. a\n   1. b!", doc("1. a\n   1. b").typed(1, "b!").toMarkdown())
    }

    @Test
    fun `ticking a nested item keeps its indentation`() {
        assertEquals("- [ ] parent\n  - [x] child one\n  - [x] child two\n- [ ] next", EditorOps.check(doc(NESTED), 1, true).toMarkdown())
    }

    @Test
    fun `enter splits a nested item into two on the same level`() {
        val end = EditorOps.enter(doc(NESTED), 1, 5)
        assertEquals("- [ ] parent\n  - [ ] child\n  - [ ]  one\n  - [x] child two\n- [ ] next", end.doc.toMarkdown())
        val start = EditorOps.enter(doc(NESTED), 1, 0)
        assertEquals("- [ ] parent\n  - [ ] \n  - [ ] child one\n  - [x] child two\n- [ ] next", start.doc.toMarkdown())
    }

    @Test
    fun `enter in a parent leaves its children on the next line`() {
        val e = EditorOps.enter(doc("- [ ] parent\n  - a plain child"), 0, 6)
        assertEquals("- [ ] parent\n- [ ] \n  - a plain child", e.doc.toMarkdown())
    }

    @Test
    fun `enter on an empty nested item, and backspace at the start of one, move it out one level`() {
        val src = "- [ ] a\n  - [ ] b\n    - [ ] \n- [ ] c"
        val entered = EditorOps.enter(doc(src), 2, 0)
        assertEquals("- [ ] a\n  - [ ] b\n  - [ ] \n- [ ] c", entered.doc.toMarkdown())
        assertEquals(2, entered.focus)

        val back = EditorOps.backspaceAtStart(doc(NESTED), 1)!!
        assertEquals("- [ ] parent\n- [ ] child one\n  - [x] child two\n- [ ] next", back.doc.toMarkdown())
        assertEquals(1, back.focus)
    }

    @Test
    fun `a task after a bullet under a task stays a task`() {
        val d = doc("- [ ] with\n  - a plain child\n- [ ] last")
        assertEquals(listOf(BlockKind.Task, BlockKind.Bullet, BlockKind.Task), d.blocks.map { it.kind })
    }

    @Test
    fun `numbering carries on past what is nested under an item`() {
        val d = doc("1. a\n   - x\n2. b")
        assertEquals("1. a\n   - x\n2. b!", d.typed(2, "b!").toMarkdown())
        assertEquals(2, numberOf(d.blocks, 2))
    }

    @Test
    fun `blocks sit as deep as the lists they are nested in`() {
        assertEquals(listOf(0, 1, 2, 1, 0), depthsOf(doc("- a\n  - b\n    - c\n  - d\n- e").blocks))
        // One space is not enough to nest under a marker, and a list that starts indented has nothing to sit under.
        assertEquals(listOf(0, 0), depthsOf(doc("  - a\n   - b").blocks))
    }

    @Test
    fun `tasks and steps under a numbered step sit as deep as they were written`() {
        assertEquals(listOf(0, 1, 1), depthsOf(doc("1. a\n   - [ ] b\n   - [ ] c").blocks))
        assertEquals(listOf(0, 1, 1), depthsOf(doc("10. a\n    - [ ] b\n    - [ ] c").blocks))
        assertEquals(listOf(0, 1, 2, 2), depthsOf(doc("- [ ] a\n  1. b\n     - [ ] c\n     - [ ] d").blocks))
        assertEquals(listOf(0, 1, 2, 0), depthsOf(doc("1. a\n   - [ ] b\n     1. c\n2. d").blocks))
    }

    @Test
    fun `editing a code block under an item keeps it in the item`() {
        val d = doc("1. a\n\n   ```sh\n   run\n     deeper\n\n   last\n   ```\n2. b")
        assertEquals("run\n  deeper\n\nlast", d.blocks[1].text)
        assertEquals("1. a\n\n   ```sh\n   go\n     on\n   ```\n2. b", d.typed(1, "go\n  on").toMarkdown())
        assertEquals(listOf(0, 1, 0), depthsOf(d.blocks))
        assertEquals(2, numberOf(d.blocks, 2))
        assertEquals("1. a\n\n   ```sh\n   run\n     deeper\n\n   last\n   ```\n2. b!", d.typed(2, "b!").toMarkdown())
    }

    @Test
    fun `a code block at the margin ends the list above it`() {
        val d = doc("- a\n  - b\n\n```\n  x\n```")
        assertEquals("  x", d.blocks[2].text)
        assertEquals("- a\n  - b\n\n```\n  y\n```", d.typed(2, "  y").toMarkdown())
        assertEquals(listOf(0, 1, 0), depthsOf(d.blocks))
    }

    @Test
    fun `a wrapped line stays in its item`() {
        val d = doc("1. a\n   more\n2. b")
        assertEquals(listOf(BlockKind.Numbered, BlockKind.Numbered), d.blocks.map { it.kind })
        assertEquals("a\nmore", d.blocks[0].text)
        assertEquals(2, numberOf(d.blocks, 1))
        assertEquals("1. a!\n   more\n2. b", d.typed(0, "a!\nmore").toMarkdown())
        assertEquals("1. a\n   more\n2. b!", d.typed(1, "b!").toMarkdown())
    }

    @Test
    fun `a wrapped line is written under the text of every kind of item, nested or not`() {
        for (src in listOf("- a\n  more\n- b", "- [ ] a\n  more\n- [ ] b", "- a\n  - b\n    more\n  - c", "1. a\n   more", TEN)) {
            val d = doc(src)
            assertEquals(src, true, d.blocks.all { it.isListItem })
            val at = d.blocks.indexOfFirst { '\n' in it.text }
            assertEquals(src.replace("more", "more!"), d.typed(at, d.blocks[at].text + "!").toMarkdown())
        }
    }
}
