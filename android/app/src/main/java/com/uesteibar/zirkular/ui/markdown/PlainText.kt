package com.uesteibar.zirkular.ui.markdown

private val WHITESPACE = Regex("\\s+")

/** Markdown as one line of plain words, with the marks taken off: the web's `plainText`. [nameOf] says what a mention's id reads as. */
fun plainText(source: String, nameOf: (String) -> String = ::mentionId): String = oneLine(plainLines(source, nameOf))

/** Markdown in plain words, with a line for each line of a text or a list, and one for a whole table or code block. */
fun plainLines(source: String, nameOf: (String) -> String = ::mentionId): String =
    PlainWords(nameOf).of(parseMarkdown(source)).lineSequence().map(::oneLine).filter { it.isNotEmpty() }.joinToString("\n")

private fun mentionId(id: String) = "@$id"

private fun oneLine(text: String) = WHITESPACE.replace(text, " ").trim()

private class PlainWords(private val nameOf: (String) -> String) {
    fun of(blocks: List<Block>): String = blocks.joinToString("\n", transform = ::block)

    private fun inline(parts: List<Inline>): String = parts.joinToString("") { p ->
        when (p) {
            is Inline.Text -> p.text
            is Inline.Code -> p.text
            Inline.Br -> "\n"
            is Inline.Strong -> inline(p.children)
            is Inline.Em -> inline(p.children)
            is Inline.Link -> inline(p.children)
            is Inline.Mention -> nameOf(p.id)
            is Inline.IssueRef -> p.key
            is Inline.File -> " ${p.alt} "
        }
    }

    private fun item(own: List<Inline>, nested: List<Block>) = inline(own) + "\n" + of(nested)

    private fun list(items: List<List<Inline>>, nested: List<List<Block>>) =
        items.mapIndexed { k, own -> item(own, nested.getOrNull(k).orEmpty()) }.joinToString("\n")

    private fun block(b: Block): String = when (b) {
        is Block.Paragraph -> inline(b.children)
        is Block.Heading -> inline(b.children)
        is Block.Quote -> inline(b.children)
        is Block.Bullets -> list(b.items, b.nested)
        is Block.Numbered -> list(b.items, b.nested)
        is Block.Tasks -> b.items.joinToString("\n") { t -> item(t.children, t.nested) }
        is Block.Pre -> oneLine(b.text)
        is Block.Table -> (listOf(b.head) + b.rows).flatten().joinToString(" ") { inline(it) }
        Block.Rule -> ""
    }
}
