package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Every string the reader's tests parse, and the shapes real descriptions take. */
internal val FIXTURES = listOf(
    "one\ntwo\n\nthree",
    "a **b** *c* `d` [e](https://x.test)",
    "[x](javascript:alert(1))",
    "ping @{m_abc12} now",
    "- a\n- b",
    "1. a\n2. b",
    "```\n**x** @{m_1}\n```",
    "## Title",
    "> said",
    "  \n ",
    "- [ ] one\n- [x] two",
    "```ts\nlet a = 1\n```",
    "a\n\n---\n\nb",
    "blocked by ZIR-12, not (ZIR-3).",
    "xZIR-12 and `ZIR-12` and [ZIR-12](https://x.test)",
    "see https://x.test/a?x=1 now",
    "(https://x.test/a)",
    "https://x.test/a_(b))."  ,
    "![shot one](/api/files/a_ef1a8a4c6ae9/shot.png)",
    "before ![x](/api/files/a_ef1a8a4c6ae9/x.png) **after**",
    "![cat](https://x.test/cat.png)",
    "[report](/api/files/a_ef1a8a4c6ae9/report.pdf)",
    // what the web writes, and what hand-written Markdown does differently
    "# One\n\ntext\n\n## Two\n\n- a\n- b\n\n1. x\n2. y\n\n- [ ] t\n- [x] u\n\n> q\n> r\n\n```\ncode\n\nmore\n```\n\n---\n\nend",
    "* star\n* bullets\n\n3) odd\n7) numbers\n\n***\n\n___\n\n- - -",
    "#   spaced heading   \n\n\n\ntext   \n\n\n\n",
    "\n\n  leading blank lines\ntrailing spaces  \n",
    "```\nunterminated fence\n- not a list",
    "line one\n- list right under text\nline two",
    "  - indented\n    - nested",
    "windows\r\nline endings\r\n\r\n- a\r\n- b\r\n",
    "",
    "\n",
    "   ",
)

class EditorDocTest {
    @Test
    fun `parsing then serializing an untouched document returns the same text`() {
        FIXTURES.forEach { assertEquals(it, EditorDoc.parse(it).toMarkdown()) }
    }

    @Test
    fun `any text, however odd, comes back unchanged when nothing is edited`() {
        val pieces = listOf(
            "a", "b c", "# h", "## h2 ", "- x", "* y", "1. n", "2) m", "- [ ] t", "- [X] u", "> q", ">q", "```", "```kt", "---", "* * *",
            "", " ", "  ", "**b**", "@{m_1}", "ZIR-4", "![a](/api/files/a_0123456789ab/a.png)", "\r", "\t- tab",
        )
        val random = Random(86)
        repeat(2_000) {
            val text = List(random.nextInt(0, 12)) { pieces[random.nextInt(pieces.size)] }
                .joinToString(separator = "") { it + listOf("\n", "\n\n", "\n\n\n", "")[random.nextInt(4)] }
            assertEquals(text, EditorDoc.parse(text).toMarkdown())
        }
    }

    @Test
    fun `blocks follow the reader, one per list item and quote line`() {
        val doc = EditorDoc.parse("# T\n\nsome\ntext\n\n- a\n- b\n\n1. c\n\n- [x] d\n\n> e\n> f\n\n```kt\nx\ny\n```\n\n---")
        assertEquals(
            listOf(
                BlockKind.Heading, BlockKind.Paragraph, BlockKind.Bullet, BlockKind.Bullet, BlockKind.Numbered,
                BlockKind.Task, BlockKind.Quote, BlockKind.Quote, BlockKind.Code, BlockKind.Rule,
            ),
            doc.blocks.map { it.kind },
        )
        assertEquals(1, doc.blocks[0].level)
        assertEquals("some\ntext", doc.blocks[1].text)
        assertTrue(doc.blocks[5].checked)
        assertEquals("kt", doc.blocks[8].lang)
        assertEquals("x\ny", doc.blocks[8].text)
    }

    @Test
    fun `an edited block is written in canonical form and the rest stays as it was`() {
        val src = "* star\n* bullets\n\n\n#   spaced\n\nplain"
        val doc = EditorDoc.parse(src)
        val edited = doc.copy(blocks = doc.blocks.mapIndexed { i, b -> if (i == 1) b.withText("bullets!") else b })
        assertEquals("* star\n- bullets!\n\n\n#   spaced\n\nplain", edited.toMarkdown())
    }

    @Test
    fun `canonical form of each kind`() {
        fun md(vararg b: EditorBlock) = EditorDoc(b.toList()).toMarkdown()
        assertEquals("## T", md(EditorBlock(BlockKind.Heading, "T", level = 2)))
        assertEquals("- a\n- b", md(EditorBlock(BlockKind.Bullet, "a"), EditorBlock(BlockKind.Bullet, "b")))
        assertEquals("1. a\n2. b", md(EditorBlock(BlockKind.Numbered, "a"), EditorBlock(BlockKind.Numbered, "b")))
        assertEquals("- [ ] a\n- [x] b", md(EditorBlock(BlockKind.Task, "a"), EditorBlock(BlockKind.Task, "b", checked = true)))
        assertEquals("> a\n> b", md(EditorBlock(BlockKind.Quote, "a"), EditorBlock(BlockKind.Quote, "b")))
        assertEquals("```ts\nx\n```", md(EditorBlock(BlockKind.Code, "x", lang = "ts")))
        assertEquals("a\n\n---\n\nb", md(EditorBlock(BlockKind.Paragraph, "a"), EditorBlock(BlockKind.Rule, ""), EditorBlock(BlockKind.Paragraph, "b")))
        assertEquals("a\n\n- b", md(EditorBlock(BlockKind.Paragraph, "a"), EditorBlock(BlockKind.Bullet, "b")))
    }

    @Test
    fun `empty paragraphs the writer left do not reach the saved text`() {
        val doc = EditorDoc(listOf(EditorBlock(BlockKind.Paragraph, "a"), EditorBlock(BlockKind.Paragraph, ""), EditorBlock(BlockKind.Paragraph, "b"), EditorBlock(BlockKind.Paragraph, "")))
        assertEquals("a\n\nb", doc.toMarkdown())
    }

    @Test
    fun `a document that parses to nothing still has one place to type`() {
        assertEquals(1, EditorDoc.parse("").blocksToShow().size)
        assertEquals("", EditorDoc.parse("").blocksToShow().single().text)
    }
}
