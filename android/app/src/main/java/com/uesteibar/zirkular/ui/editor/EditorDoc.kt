package com.uesteibar.zirkular.ui.editor

import java.util.concurrent.atomic.AtomicLong

/** The kinds of block the editor knows: the Markdown the reader draws (`ui/markdown`). */
enum class BlockKind { Paragraph, Heading, Bullet, Numbered, Task, Quote, Code, Rule }

private val blockIds = AtomicLong(0)

/**
 * One block of the document. A list item and a quote line are one block each, as in any editor.
 * [text] is the block's inline Markdown as it is typed (the body for [BlockKind.Code]).
 *
 * [source] is the block's text exactly as it was read; it stays until the block is edited, so that a
 * document nobody changed is saved byte for byte, whatever the writer's habits (`*` bullets, spaced
 * headings, odd numbering). [gap] is what separated the block from the one before; `null` asks for the
 * usual one.
 */
data class EditorBlock(
    val kind: BlockKind,
    val text: String,
    val level: Int = 1,
    val checked: Boolean = false,
    val lang: String? = null,
    val source: String? = null,
    val gap: String? = null,
    val id: Long = blockIds.incrementAndGet(),
) {
    /** The same block with other text; the original source no longer says what it holds. */
    fun withText(text: String): EditorBlock = if (text == this.text) this else copy(text = text, source = null)

    fun edited(
        kind: BlockKind = this.kind,
        level: Int = this.level,
        checked: Boolean = this.checked,
        lang: String? = this.lang,
        text: String = this.text,
    ): EditorBlock =
        if (kind == this.kind && level == this.level && checked == this.checked && lang == this.lang && text == this.text) this
        else copy(kind = kind, level = level, checked = checked, lang = lang, text = text, source = null)

    /** An empty paragraph the writer left: it has nothing to say in Markdown. */
    internal val isBlankParagraph: Boolean get() = source == null && kind == BlockKind.Paragraph && text.isBlank()

    internal fun canonical(number: Int): String = when (kind) {
        BlockKind.Paragraph -> text
        BlockKind.Heading -> "#".repeat(level.coerceIn(1, MAX_HEADING)) + " " + text
        BlockKind.Bullet -> "- $text"
        BlockKind.Numbered -> "$number. $text"
        BlockKind.Task -> "- [${if (checked) "x" else " "}] $text"
        BlockKind.Quote -> "> $text"
        BlockKind.Code -> FENCE + (lang ?: "") + "\n" + text + "\n" + FENCE
        BlockKind.Rule -> RULE_TEXT
    }
}

internal const val MAX_HEADING = 4
internal const val FENCE = "```"
internal const val RULE_TEXT = "---"
private const val LINE_GAP = "\n"
private const val BLOCK_GAP = "\n\n"

private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
private val HEADING = Regex("""^(#{1,4})\s+(.*)$""")
private val TASK = Regex("""^\s*[-*]\s+\[([ xX])\]\s+(.*)$""")
private val BULLET = Regex("""^\s*[-*]\s+(.*)$""")
private val NUMBERED = Regex("""^\s*\d+[.)]\s+(.*)$""")
private val QUOTE = Regex("""^>\s?(.*)$""")
private val SPACES = Regex("\\s+")

/** The document: blocks in order, and the whitespace that trails the last one. */
data class EditorDoc(val blocks: List<EditorBlock> = emptyList(), val trail: String = "") {

    /** The blocks to draw: a document with none has one empty paragraph to type in. */
    fun blocksToShow(): List<EditorBlock> = blocks.ifEmpty { listOf(EditorBlock(BlockKind.Paragraph, "")) }

    fun toMarkdown(): String {
        val out = StringBuilder()
        var before: EditorBlock? = null
        var number = 0
        for (b in blocks) {
            if (b.isBlankParagraph) continue
            number = if (b.kind == BlockKind.Numbered && before?.kind == BlockKind.Numbered) number + 1 else 1
            out.append(b.gap ?: before?.let { usualGap(it, b) }.orEmpty())
            out.append(b.source ?: b.canonical(number))
            before = b
        }
        return out.append(trail).toString()
    }

    companion object {
        /** The Markdown of one block, laid out as the reader reads it (`parseMarkdown`). */
        fun parse(src: String): EditorDoc {
            val lines = src.split('\n')
            val starts = IntArray(lines.size)
            var offset = 0
            lines.forEachIndexed { i, l ->
                starts[i] = offset
                offset += l.length + 1
            }
            val flat = lines.map { it.removeSuffix("\r") }
            val found = mutableListOf<Found>()

            var para = -1
            fun flush(end: Int) {
                if (para >= 0) found += Found(para, end, EditorBlock(BlockKind.Paragraph, flat.subList(para, end + 1).joinToString("\n")))
                para = -1
            }

            var k = 0
            while (k < flat.size) {
                val line = flat[k]
                if (line.trim().startsWith(FENCE)) {
                    flush(k - 1)
                    val lang = line.trim().removePrefix(FENCE).trim().split(SPACES).first().ifEmpty { null }
                    val from = k++
                    val body = mutableListOf<String>()
                    while (k < flat.size && !flat[k].trim().startsWith(FENCE)) body += flat[k++]
                    val to = minOf(k, flat.size - 1)
                    found += Found(from, to, EditorBlock(BlockKind.Code, body.joinToString("\n"), lang = lang))
                    k++
                    continue
                }
                if (line.isBlank()) {
                    flush(k - 1)
                    k++
                    continue
                }
                if (RULE.matches(line)) {
                    flush(k - 1)
                    found += Found(k, k, EditorBlock(BlockKind.Rule, ""))
                    k++
                    continue
                }
                val heading = HEADING.find(line)
                if (heading != null) {
                    flush(k - 1)
                    found += Found(k, k, EditorBlock(BlockKind.Heading, heading.groupValues[2], level = heading.groupValues[1].length))
                    k++
                    continue
                }
                val item = item(line)
                if (item != null) {
                    flush(k - 1)
                    val (kind, _) = item
                    while (k < flat.size) {
                        val block = next(kind, flat[k]) ?: break
                        found += Found(k, k, block)
                        k++
                    }
                    continue
                }
                val quote = QUOTE.find(line)
                if (quote != null) {
                    flush(k - 1)
                    while (k < flat.size) {
                        val q = QUOTE.find(flat[k]) ?: break
                        found += Found(k, k, EditorBlock(BlockKind.Quote, q.groupValues[1]))
                        k++
                    }
                    continue
                }
                if (para < 0) para = k
                k++
            }
            flush(flat.size - 1)

            var prevEnd = 0
            val blocks = found.map { f ->
                val from = starts[f.from]
                val to = starts[f.to] + lines[f.to].length
                val block = f.block.copy(source = src.substring(from, to), gap = src.substring(prevEnd, from))
                prevEnd = to
                block
            }
            return EditorDoc(blocks, src.substring(prevEnd))
        }

        /** The next line of a run of [kind]: a bullet run takes task lines too, as the reader does. */
        private fun next(kind: BlockKind, line: String): EditorBlock? = when (kind) {
            BlockKind.Bullet -> BULLET.find(line)?.let { EditorBlock(BlockKind.Bullet, it.groupValues[1]) }
            else -> item(line)?.takeIf { it.first == kind }?.second
        }

        /** A list item on one line, as a block of the kind of list it belongs to. */
        private fun item(line: String): Pair<BlockKind, EditorBlock>? {
            TASK.find(line)?.let { return BlockKind.Task to EditorBlock(BlockKind.Task, it.groupValues[2], checked = it.groupValues[1] != " ") }
            BULLET.find(line)?.let { return BlockKind.Bullet to EditorBlock(BlockKind.Bullet, it.groupValues[1]) }
            NUMBERED.find(line)?.let { return BlockKind.Numbered to EditorBlock(BlockKind.Numbered, it.groupValues[1]) }
            return null
        }
    }

    private class Found(val from: Int, val to: Int, val block: EditorBlock)
}

/** Items of one list, and the lines of one quote, sit on consecutive lines; anything else is a paragraph apart. */
internal fun usualGap(before: EditorBlock, block: EditorBlock): String =
    if (before.kind == block.kind && block.kind in RUN_KINDS) LINE_GAP else BLOCK_GAP

private val RUN_KINDS = setOf(BlockKind.Bullet, BlockKind.Numbered, BlockKind.Task, BlockKind.Quote)
