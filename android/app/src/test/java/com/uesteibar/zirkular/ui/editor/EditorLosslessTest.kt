package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/** Markdown the editor does not draw, or that looks as if it might be rewritten: each stays as typed. */
private val AS_TYPED = listOf(
    "| a | b |\n|---|---|\n| 1 | 2 |",
    "a ~~gone~~ b",
    "##### five",
    "- # heading",
    "1. [ ] x",
    "[ ] text",
    "[[x]]",
    "<div>hi</div>",
    "a<br>b",
    "<!-- note -->",
    "Vec<String> and a -> b",
    "R&D &amp; co",
    "snake_case \\_x",
    "~20 and 2 * 3",
    "![x](https://x.test/a.png)",
    "[ref]: https://x.test",
    "text[^1]\n\n[^1]: note",
    "Title\n=====",
    "~~~\ncode\n~~~",
    "    indented code",
    "## closed ##",
    "see https://x.test/a",
    "**ZIR-151** and **`code`**",
    "1. a\n11b. text",
)

private fun doc(src: String) = EditorDoc.parse(src)

private fun EditorDoc.typed(i: Int, text: String) = copy(blocks = blocks.mapIndexed { k, b -> if (k == i) b.withText(text) else b })

private fun EditorDoc.typedAtEnd(i: Int) = typed(i, blocks[i].text + "x")

/** What the editor must not delete or re-spell. The web's `lossless.test.ts`. */
class EditorLosslessTest {
    @Test
    fun `editing another block leaves every byte of the rest`() {
        AS_TYPED.forEach {
            val d = doc("$it\n\nlast")
            assertEquals("$it\n\nlastx", d.typedAtEnd(d.blocks.lastIndex).toMarkdown())
        }
    }

    @Test
    fun `editing the line itself adds only what was typed`() {
        AS_TYPED.forEach {
            val d = doc(it)
            assertEquals("${it}x", d.typedAtEnd(d.blocks.lastIndex).toMarkdown())
        }
    }

    @Test
    fun `an edited line of a numbered list keeps its number`() {
        val src = "3. a\n4. b\n5. c"
        assertEquals("3. a!\n4. b\n5. c", doc(src).typed(0, "a!").toMarkdown())
        assertEquals("3. a\n4. b!\n5. c", doc(src).typed(1, "b!").toMarkdown())
        assertEquals("1. a\n1. b!", doc("1. a\n1. b").typed(1, "b!").toMarkdown())
        assertEquals(listOf(3, 4, 5), (0..2).map { numberOf(doc(src).blocks, it) })
    }

    @Test
    fun `a new item counts on from the list's start`() {
        assertEquals("7. a\n8. b", EditorOps.enter(doc("7. ab"), 0, 1).doc.toMarkdown())
        assertEquals("3. \n3. a", EditorOps.enter(doc("3. a"), 0, 0).doc.toMarkdown())
        val fresh = EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "3. c")))
        assertEquals("3. c", EditorOps.shortcut(fresh, 0, 3)!!.doc.toMarkdown())
    }

    @Test
    fun `an item moved out of its list is numbered where it lands`() {
        val moved = EditorOps.backspaceAtStart(doc("3. a\n   1. b"), 1)!!
        assertEquals("3. a\n4. b", moved.doc.toMarkdown())
    }

    @Test
    fun `an empty item on the last line is still an item once the server has trimmed the text`() {
        val task = EditorOps.enter(doc("- [ ] a"), 0, 1).doc.toMarkdown()
        assertEquals("- [ ] a\n- [ ] &nbsp;", task)
        assertEquals("- &nbsp;", doc("- x").typed(0, "").toMarkdown())
        assertEquals("1. &nbsp;", doc("1. x").typed(0, "").toMarkdown())
        assertEquals("- \n- b", doc("- a\n- b").typed(0, "").toMarkdown())
        assertEquals("- &nbsp;\n  - b", doc("- a\n  - b").typed(0, "").toMarkdown())
    }

    @Test
    fun `a stored empty item opens empty`() {
        listOf("- &nbsp;" to BlockKind.Bullet, "- [ ] &nbsp;" to BlockKind.Task, "2. &nbsp;" to BlockKind.Numbered).forEach { (src, kind) ->
            val d = doc(src)
            assertEquals(kind, d.blocks.single().kind)
            assertEquals("", d.blocks.single().text)
            assertEquals(src, d.toMarkdown())
        }
    }

    @Test
    fun `a line break inside a task stays one task`() {
        val written = doc("- [ ] a").typed(0, "a\nb").toMarkdown()
        assertEquals("- [ ] a\n  b", written)
        assertEquals(listOf("a\nb"), doc(written).blocks.map { it.text })
    }

    @Test
    fun `an empty quote is a quote`() {
        assertEquals(BlockKind.Quote, doc(">").blocks.single().kind)
        assertEquals(">\n\nlastx", doc(">\n\nlast").typed(1, "lastx").toMarkdown())
    }
}
