package com.uesteibar.zirkular.ui.markdown

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** The web's markdown tests (web/src/ui/markdown.test.ts), in the same order. */
class MarkdownParserTest {
    private fun text(s: String) = Inline.Text(s)
    private fun p(vararg c: Inline) = Block.Paragraph(c.toList())
    private fun link(href: String) = Inline.Link(href, listOf(text(href)))

    @Test
    fun `splits paragraphs on blank lines and keeps single line breaks`() {
        assertEquals(
            listOf(p(text("one"), Inline.Br, text("two")), p(text("three"))),
            parseMarkdown("one\ntwo\n\nthree"),
        )
    }

    @Test
    fun `reads bold, italic, code and safe links inline`() {
        assertEquals(
            listOf(
                p(
                    text("a "), Inline.Strong(listOf(text("b"))), text(" "), Inline.Em(listOf(text("c"))), text(" "),
                    Inline.Code("d"), text(" "), Inline.Link("https://x.test", listOf(text("e"))),
                ),
            ),
            parseMarkdown("a **b** *c* `d` [e](https://x.test)"),
        )
    }

    @Test
    fun `does not turn a script link into a link`() {
        val blocks = parseMarkdown("[x](javascript:alert(1))")
        assertFalse(flatten(blocks).any { it is Inline.Link })
    }

    @Test
    fun `finds mentions by id`() {
        assertEquals(
            listOf(p(text("ping "), Inline.Mention("m_abc12"), text(" now"))),
            parseMarkdown("ping @{m_abc12} now"),
        )
    }

    @Test
    fun `reads bullet and numbered lists`() {
        assertEquals(listOf(Block.Bullets(listOf(listOf(text("a")), listOf(text("b"))))), parseMarkdown("- a\n- b"))
        assertTrue(parseMarkdown("1. a\n2. b").first() is Block.Numbered)
    }

    @Test
    fun `keeps the number a numbered list starts at`() {
        assertEquals(listOf(Block.Numbered(listOf(listOf(text("a")), listOf(text("b"))), start = 5)), parseMarkdown("5. a\n6. b"))
        assertEquals(listOf(Block.Numbered(listOf(listOf(text("a"))), start = 1)), parseMarkdown("1. a"))
    }

    @Test
    fun `keeps the start of a numbered list nested in another`() {
        assertEquals(
            listOf(Block.Bullets(listOf(listOf(text("a"))), listOf(listOf(Block.Numbered(listOf(listOf(text("b"))), start = 5))))),
            parseMarkdown("- a\n  5. b"),
        )
    }

    @Test
    fun `keeps a fenced block verbatim, with no inline parsing inside`() {
        assertEquals(listOf(Block.Pre("**x** @{m_1}")), parseMarkdown("```\n**x** @{m_1}\n```"))
    }

    @Test
    fun `reads headings and quotes`() {
        assertEquals(2, (parseMarkdown("## Title").first() as Block.Heading).level)
        assertTrue(parseMarkdown("> said").first() is Block.Quote)
    }

    @Test
    fun `gives no blocks for empty text`() {
        assertEquals(emptyList<Block>(), parseMarkdown("  \n "))
    }

    @Test
    fun `reads a checklist with its checked state`() {
        assertEquals(
            listOf(Block.Tasks(listOf(Block.Task(false, listOf(text("one"))), Block.Task(true, listOf(text("two")))))),
            parseMarkdown("- [ ] one\n- [x] two"),
        )
    }

    @Test
    fun `keeps the language of a fenced block`() {
        assertEquals(listOf(Block.Pre("let a = 1", "ts")), parseMarkdown("```ts\nlet a = 1\n```"))
    }

    @Test
    fun `reads a rule between blocks`() {
        assertEquals(listOf(Block.Paragraph::class, Block.Rule::class, Block.Paragraph::class), parseMarkdown("a\n\n---\n\nb").map { it::class })
    }

    @Test
    fun `finds an issue key as a mention of that issue`() {
        assertEquals(
            listOf(p(text("blocked by "), Inline.IssueRef("ZIR-12"), text(", not ("), Inline.IssueRef("ZIR-3"), text(")."))),
            parseMarkdown("blocked by ZIR-12, not (ZIR-3)."),
        )
    }

    @Test
    fun `leaves a key inside a word, a code span or a link label alone`() {
        val blocks = parseMarkdown("xZIR-12 and `ZIR-12` and [ZIR-12](https://x.test)")
        assertFalse(flatten(blocks).any { it is Inline.IssueRef })
    }

    @Test
    fun `turns an http or https address into a link with the full address as its text`() {
        assertEquals(
            listOf(p(text("see "), link("https://x.test/a?x=1"), text(" now"))),
            parseMarkdown("see https://x.test/a?x=1 now"),
        )
        assertEquals(listOf(p(link("http://x.test"))), parseMarkdown("http://x.test"))
    }

    @Test
    fun `leaves trailing punctuation outside the link`() {
        for (mark in listOf(".", ",", ";", ":", "!", "?")) {
            assertEquals(listOf(p(text("see "), link("https://x.test/a"), text(mark))), parseMarkdown("see https://x.test/a$mark"))
        }
    }

    @Test
    fun `leaves an unbalanced closing paren outside and keeps a balanced pair inside`() {
        assertEquals(listOf(p(text("("), link("https://x.test/a"), text(")"))), parseMarkdown("(https://x.test/a)"))
        assertEquals(listOf(p(link("https://x.test/a_(b)"))), parseMarkdown("https://x.test/a_(b)"))
        assertEquals(listOf(p(link("https://x.test/a_(b)"), text(")."))), parseMarkdown("https://x.test/a_(b))."))
    }

    @Test
    fun `reads two URLs on one line`() {
        assertEquals(
            listOf(p(text("a "), link("https://x.test/one"), text(" and "), link("http://y.test/two"), text("."))),
            parseMarkdown("a https://x.test/one and http://y.test/two."),
        )
    }

    @Test
    fun `does not autolink inside a code span, a code block or a link`() {
        assertEquals(listOf(p(Inline.Code("https://x.test/a"))), parseMarkdown("`https://x.test/a`"))
        assertEquals(listOf(Block.Pre("https://x.test/a")), parseMarkdown("```\nhttps://x.test/a\n```"))
        assertEquals(
            listOf(p(Inline.Link("https://y.test", listOf(text("https://x.test/a"))))),
            parseMarkdown("[https://x.test/a](https://y.test)"),
        )
    }

    @Test
    fun `keeps an issue key inside a URL as part of the link`() {
        assertEquals(listOf(p(link("https://x.test/issue/ZIR-12"))), parseMarkdown("https://x.test/issue/ZIR-12"))
    }

    @Test
    fun `does not autolink www addresses, bare emails or other schemes`() {
        for (t in listOf("www.x.test", "me@x.test", "ftp://x.test/a", "mailto:me@x.test", "xhttps://x.test/a")) {
            assertFalse(t, flatten(parseMarkdown(t)).any { it is Inline.Link })
        }
    }

    private val url = "/api/files/a_ef1a8a4c6ae9/shot-one.png"

    @Test
    fun `turns an image of one of our files into a file, with its own alt text`() {
        assertEquals(listOf(p(Inline.File("a_ef1a8a4c6ae9", "shot one"))), parseMarkdown("![shot one]($url)"))
    }

    @Test
    fun `keeps the text around a file and the rest of the line`() {
        val children = (parseMarkdown("before ![x]($url) **after**").single() as Block.Paragraph).children
        assertEquals(listOf(text("before "), Inline.File("a_ef1a8a4c6ae9", "x"), text(" ")), children.take(3))
        assertTrue(children[3] is Inline.Strong)
    }

    @Test
    fun `an image from anywhere else is a plain link, so nothing is fetched on its own`() {
        assertEquals(
            listOf(p(Inline.Link("https://x.test/cat.png", listOf(text("cat"))))),
            parseMarkdown("![cat](https://x.test/cat.png)"),
        )
        assertEquals(
            listOf(p(Inline.Link("https://x.test/cat.png", listOf(text("https://x.test/cat.png"))))),
            parseMarkdown("![](https://x.test/cat.png)"),
        )
    }

    @Test
    fun `an image that looks like ours on another host is a plain link too`() {
        val children = (parseMarkdown("![x](https://evil.test/api/files/a_ef1a8a4c6ae9/x.png)").single() as Block.Paragraph).children
        assertTrue(children.single() is Inline.Link)
    }

    @Test
    fun `an image with an unsafe address stays text`() {
        assertEquals(listOf(p(text("![x](javascript:alert(1))"))), parseMarkdown("![x](javascript:alert(1))"))
    }

    @Test
    fun `a link to one of our files is still a link, not a picture`() {
        val children = (parseMarkdown("[report](/api/files/a_ef1a8a4c6ae9/report.pdf)").single() as Block.Paragraph).children
        assertEquals("/api/files/a_ef1a8a4c6ae9/report.pdf", (children.single() as Inline.Link).href)
        assertTrue(children.none { it is Inline.File })
    }

    private fun flatten(blocks: List<Block>): List<Inline> = blocks.flatMap { b ->
        when (b) {
            is Block.Paragraph -> walk(b.children)
            is Block.Heading -> walk(b.children)
            is Block.Quote -> walk(b.children)
            is Block.Bullets -> b.items.flatMap(::walk)
            is Block.Numbered -> b.items.flatMap(::walk)
            is Block.Tasks -> b.items.flatMap { walk(it.children) }
            else -> emptyList()
        }
    }

    private fun walk(inlines: List<Inline>): List<Inline> = inlines.flatMap {
        when (it) {
            is Inline.Strong -> listOf(it) + walk(it.children)
            is Inline.Em -> listOf(it) + walk(it.children)
            is Inline.Link -> listOf(it) + walk(it.children)
            else -> listOf(it)
        }
    }

    @Test
    fun `reads what a list item nests under it`() {
        val tasks = Block.Tasks(
            listOf(
                Block.Task(false, listOf(text("parent")), listOf(Block.Tasks(listOf(Block.Task(true, listOf(text("child"))))))),
                Block.Task(false, listOf(text("with")), listOf(Block.Bullets(listOf(listOf(text("plain")))))),
                Block.Task(false, listOf(text("last"))),
            ),
        )
        assertEquals(listOf(tasks), parseMarkdown("- [ ] parent\n  - [x] child\n- [ ] with\n  - plain\n- [ ] last"))
    }

    @Test
    fun `reads numbers under bullets, text that goes on, and an item with no text of its own`() {
        val numbered = Block.Numbered(listOf(listOf(text("one"))))
        assertEquals(
            listOf(Block.Bullets(listOf(listOf(text("a"), Inline.Br, text("more"))), listOf(listOf(numbered, p(text("second")))))),
            parseMarkdown("- a\n  more\n  1. one\n\n  second"),
        )
        assertEquals(
            listOf(Block.Tasks(listOf(Block.Task(false, emptyList(), listOf(Block.Bullets(listOf(listOf(text("x"))))))))),
            parseMarkdown("- [ ] &nbsp;\n  - x"),
        )
    }

    @Test
    fun `reads tasks and steps under a numbered step at the depth they were written`() {
        assertEquals(listOf("0 a", "1 b", "1 c"), outline(parseMarkdown("1. a\n   - [ ] b\n   - [ ] c")))
        assertEquals(listOf("0 a", "1 b", "1 c"), outline(parseMarkdown("10. a\n    - [ ] b\n    - [ ] c")))
        assertEquals(listOf("0 a", "1 b", "2 c", "2 d"), outline(parseMarkdown("- [ ] a\n  1. b\n     - [ ] c\n     - [ ] d")))
        assertEquals(listOf("0 a", "1 b", "2 c", "0 d"), outline(parseMarkdown("1. a\n   - [ ] b\n     1. c\n2. d")))
    }

    @Test
    fun `reads a list with wrapped item lines as one list`() {
        for (src in listOf("1. a\n   more\n2. b", "- a\n  more\n- b", "10. a\n    more\n11. b", "- a\n  - b\n    more\n- c")) {
            assertEquals(src, 1, parseMarkdown(src).size)
        }
    }

    private fun words(s: String): List<Inline> = if (s.isEmpty()) emptyList() else listOf(text(s))
    private fun row(vararg cells: String) = cells.map(::words)
    private fun table(head: List<List<Inline>>, vararg rows: List<List<Inline>>, align: List<Align?> = head.map { null }) =
        Block.Table(align, head, rows.toList())

    @Test
    fun `reads a header, a delimiter row and body rows, with inline Markdown in the cells`() {
        val src = "| Key | Owner | Issues |\n|---|---|---|\n| `ADA` | Ada | 31 |\n| **BOB** | @{m_1} | ZIR-4 |"
        assertEquals(
            listOf(
                table(
                    row("Key", "Owner", "Issues"),
                    listOf(listOf(Inline.Code("ADA")), words("Ada"), words("31")),
                    listOf(listOf(Inline.Strong(words("BOB"))), listOf(Inline.Mention("m_1")), listOf(Inline.IssueRef("ZIR-4"))),
                ),
            ),
            parseMarkdown(src),
        )
    }

    @Test
    fun `takes the leading and trailing pipes as optional`() {
        assertEquals(listOf(table(row("a", "b"), row("1", "2"))), parseMarkdown("a | b\n--- | ---\n1 | 2"))
        assertEquals(listOf(table(row("a"), row("1"))), parseMarkdown("| a |\n|---|\n| 1 |"))
    }

    @Test
    fun `reads the alignment of each column`() {
        assertEquals(
            listOf(table(row("a", "b", "c", "d"), align = listOf(null, Align.Left, Align.Center, Align.Right))),
            parseMarkdown("|a|b|c|d|\n|---|:--|:-:|--:|"),
        )
    }

    @Test
    fun `takes an escaped pipe and a pipe inside code as part of the cell`() {
        assertEquals(
            listOf(table(row("a", "b"), listOf(words("x | y"), listOf(Inline.Code("p | q"), text(" "), Inline.Code("r | s"))))),
            parseMarkdown("| a | b |\n|---|---|\n| x \\| y | `p | q` `r \\| s` |"),
        )
    }

    @Test
    fun `keeps an empty cell, pads a short row and widens for a long one`() {
        assertEquals(
            listOf(
                table(
                    row("a", "b", ""),
                    row("", "2", ""),
                    row("1", "", ""),
                    row("1", "2", "3"),
                    align = listOf(Align.Center, null, null),
                ),
            ),
            parseMarkdown("| a | b |\n|:-:|---|\n|  | 2 |\n| 1 |\n| 1 | 2 | 3 |"),
        )
    }

    @Test
    fun `leaves text with pipes and no delimiter row, or one of another size, as text`() {
        for (src in listOf("a | b\nc | d", "| a | b |\n|---|", "| a |\n|---|---|", "| a | b |\n| x | --- |", "a\n---|---", "|\n|")) {
            assertFalse(src, parseMarkdown(src).any { it is Block.Table })
        }
    }

    @Test
    fun `starts right after a paragraph line and ends at a line with no pipe, a blank line or another block`() {
        val t = table(row("a", "b"), row("1", "2"))
        val src = "Here:\n| a | b |\n|---|---|\n| 1 | 2 |"
        assertEquals(listOf(p(text("Here:")), t, p(text("after"))), parseMarkdown("$src\nafter"))
        for (next in listOf("\n| c | d |", "- c | d", "1. c | d", "> c | d", "## c | d", "```\nc | d\n```", "---")) {
            val blocks = parseMarkdown("$src\n$next")
            assertEquals(next, t, blocks[1])
            assertEquals(next, 3, blocks.size)
        }
    }

    @Test
    fun `puts a table indented under a list item under that item`() {
        assertEquals(
            listOf(Block.Bullets(listOf(words("item")), listOf(listOf(table(row("a", "b"), row("1", "2")))))),
            parseMarkdown("- item\n\n  | a | b |\n  |---|---|\n  | 1 | 2 |"),
        )
    }

    @Test
    fun `keeps a fenced table as code`() {
        assertEquals(listOf(Block.Pre("| a |\n|---|")), parseMarkdown("```\n| a |\n|---|\n```"))
    }

    /** The text of every list item, after how deep it sits. */
    private fun outline(blocks: List<Block>, depth: Int = 0): List<String> = blocks.flatMap { block ->
        val items = when (block) {
            is Block.Tasks -> block.items.map { it.children to it.nested }
            is Block.Bullets -> block.items.mapIndexed { i, it -> it to block.nested.getOrNull(i).orEmpty() }
            is Block.Numbered -> block.items.mapIndexed { i, it -> it to block.nested.getOrNull(i).orEmpty() }
            else -> emptyList()
        }
        items.flatMap { (children, nested) ->
            listOf("$depth ${(children.single() as Inline.Text).text}") + outline(nested, depth + 1)
        }
    }

    private fun sized(columns: Int, rows: Int): String =
        (listOf("h|".repeat(columns), "-|".repeat(columns)) + List(rows) { "x|" }).joinToString("\n")

    private fun types(src: String) = parseMarkdown(src).map { it::class }

    @Test
    fun `takes a table of 50 columns or 5000 cells`() {
        for (src in listOf(sized(50, 0), sized(50, 99), sized(1, 4999))) assertEquals(listOf(Block.Table::class), types(src))
    }

    @Test
    fun `leaves a table over either limit as text, all of it`() {
        val widened = "a|b\n-|-\n" + "x|".repeat(51)
        val inner = sized(51, 0) + "\nc|d\n-|-\n1|2"
        for (src in listOf(sized(51, 0), sized(50, 100), sized(1, 5000), widened, inner)) {
            assertEquals(listOf(Block.Paragraph::class), types(src))
        }
    }

    @Test
    fun `shares the 5000 cells among the tables of one text, nested ones too`() {
        val half = sized(50, 49)
        val one = sized(1, 0)
        assertEquals(listOf(Block.Table::class, Block.Table::class, Block.Paragraph::class), types("$half\n\n$half\n\n$one"))
        // A table that does not fit leaves the rest of the budget to a later one that does.
        assertEquals(
            listOf(Block.Table::class, Block.Paragraph::class, Block.Table::class),
            types(listOf(sized(50, 98), sized(50, 1), sized(25, 1)).joinToString("\n\n")),
        )
        val listed = "- item\n\n" + sized(50, 99).lines().joinToString("\n") { "  $it" }
        assertEquals(listOf(Block.Bullets::class, Block.Paragraph::class), types("$listed\n\n$one"))
    }

    @Test
    fun `reads a huge table as text quickly`() {
        val src = sized(2000, 1000) + "\n" + "a|b\n-|-\n".repeat(2000)
        val start = System.nanoTime()
        assertEquals(listOf(Block.Paragraph::class), types(src))
        assertTrue(System.nanoTime() - start < 1_000_000_000)
    }
}
