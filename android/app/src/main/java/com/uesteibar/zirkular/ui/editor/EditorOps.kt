package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.replica.fileIdOfUrl

/** What an edit leaves: the document, the block that has the caret (in a table, its [cell]), and where in its raw text. */
data class Edit(val doc: EditorDoc, val focus: Int, val caret: Int, val cell: Long? = null)

private val PICTURE_ONLY = Regex("""^!\[[^\]\n]*\]\(([^)\s]+)\)$""")

/** A paragraph that holds one of our own pictures and nothing else: drawn as the picture, not as a field. */
fun EditorBlock.picture(): String? {
    if (kind != BlockKind.Paragraph) return null
    val url = PICTURE_ONLY.find(text.trim())?.groupValues?.get(1) ?: return null
    return fileIdOfUrl(url)
}

private val SHORTCUT = Regex("""^(#{1,4}|[-*]|\d+\.|>|```[\w+-]*) """)
private val CHECKBOX = Regex("""^\[([ xX])\] """)

/** The ways the document changes, as pure functions. Positions are offsets in a block's raw text. */
object EditorOps {

    private fun List<EditorBlock>.resetGap(vararg at: Int) = mapIndexed { i, b -> if (i in at) b.copy(gap = null) else b }

    private fun replaced(doc: EditorDoc, i: Int, with: List<EditorBlock>): List<EditorBlock> =
        doc.blocks.subList(0, i) + with + doc.blocks.subList(i + 1, doc.blocks.size)

    private fun blank(kind: BlockKind = BlockKind.Paragraph, level: Int = 1, indent: String = "") =
        EditorBlock(kind, "", level = level, indent = indent)

    private val EditorBlock.isNested: Boolean get() = isListItem && indentWidth > 0 && kind != BlockKind.Paragraph

    /** Nested item [i] one level out: beside the item it sat under, or at the margin. */
    private fun outdent(doc: EditorDoc, i: Int): Edit {
        val b = doc.blocks[i]
        val parent = doc.blocks.subList(0, i).asReversed()
            .takeWhile { it.isListItem }
            .firstOrNull { it.indentWidth < b.indentWidth }
        // Out of its list, it takes its number from the one it lands in.
        val out = b.copy(indent = parent?.indent.orEmpty(), number = null, source = null)
        return Edit(doc.copy(blocks = replaced(doc, i, listOf(out)).resetGap(i, i + 1)), i, 0)
    }

    /** A caret never rests inside an atom: it goes to the nearer edge. */
    fun safeCaret(text: String, caret: Int): Int {
        val c = caret.coerceIn(0, text.length)
        val atom = atomAround(scanInline(text), c) ?: return c
        return if (c - atom.start <= atom.end - c) atom.start else atom.end
    }

    /** Enter at [caret] of block [i]. */
    fun enter(doc: EditorDoc, i: Int, caret: Int): Edit {
        val b = doc.blocks[i]
        val at = safeCaret(b.text, caret)
        return when {
            b.kind == BlockKind.Rule || b.picture() != null -> {
                val next = replaced(doc, i, listOf(b, blank())).resetGap(i + 1)
                Edit(doc.copy(blocks = next), i + 1, 0)
            }
            b.kind == BlockKind.Code -> codeEnter(doc, i, b, at)
            b.text.isEmpty() && b.isNested -> outdent(doc, i)
            b.text.isEmpty() && b.kind != BlockKind.Paragraph -> toggle(doc, i, b.kind, b.level, 0)
            at == 0 && b.text.isNotEmpty() -> {
                // Enter at the start pushes the block down: an empty one of its kind appears above.
                val above = if (b.kind == BlockKind.Heading) blank() else blank(b.kind, indent = b.indent)
                val next = replaced(doc, i, listOf(above, b.copy(gap = null))).resetGap(i, i + 1)
                Edit(doc.copy(blocks = next), i + 1, 0)
            }
            else -> {
                val head = b.edited(text = b.text.substring(0, at))
                val tailKind = if (b.kind == BlockKind.Heading) BlockKind.Paragraph else b.kind
                val tail = EditorBlock(tailKind, b.text.substring(at), indent = b.indent)
                val next = replaced(doc, i, listOf(head, tail)).resetGap(i + 1, i + 2)
                Edit(doc.copy(blocks = next), i + 1, 0)
            }
        }
    }

    /**
     * [text] pasted over [from] until [to] in block [i], when there is a table in it: each of its blocks is one here, as on
     * the web, and the words around the caret go on before and after them. Null when there is none, or when the readers
     * would show it as text in this document.
     */
    fun paste(doc: EditorDoc, i: Int, from: Int, to: Int, text: String): Edit? {
        // With its first line indented, it would belong to a list item above it.
        val pasted = EditorDoc.parse(text.trimIndent().trimStart()).blocks
        if (pasted.none { it.kind == BlockKind.Table }) return null
        val b = doc.blocks[i]
        val before = b.text.substring(0, safeCaret(b.text, from)).trimEnd('\n')
        val after = b.text.substring(safeCaret(b.text, to)).trimStart('\n')
        val head = if (before.isBlank()) null else b.edited(text = before)
        val last = pasted.last()
        val tail = when {
            after.isBlank() -> if (last.typeable || last.kind == BlockKind.Table) null else blank()
            head == null -> b.edited(text = after)
            else -> EditorBlock(b.kind, after, level = b.level, indent = b.indent)
        }
        // Code without its end would take the blocks after it: it is written afresh, with one.
        val inside = pasted.dropLast(1) + if (last.kind == BlockKind.Code) last.copy(source = null) else last
        val first = if (head == null) i else i + 1
        val end = first + inside.size
        val with = listOfNotNull(head) + inside + listOfNotNull(tail)
        val next = doc.copy(blocks = replaced(doc, i, with).resetGap(first, end, i + with.size))
        fun EditorDoc.tables() = blocks.mapNotNull { b -> b.table?.cells?.map { cellLine(it.text) } }
        if (EditorDoc.parse(next.toMarkdown()).tables() != next.tables()) return null
        val cell = last.table?.cells?.last()
        return if (tail != null) Edit(next, end, 0) else Edit(next, end - 1, (cell ?: last).text.length, cell?.id)
    }

    private fun codeEnter(doc: EditorDoc, i: Int, b: EditorBlock, at: Int): Edit {
        val leavesCode = at == b.text.length && (b.text.endsWith("\n") || b.text.isEmpty())
        if (!leavesCode) {
            val text = b.text.substring(0, at) + "\n" + b.text.substring(at)
            return Edit(doc.copy(blocks = replaced(doc, i, listOf(b.withText(text)))), i, at + 1)
        }
        val next = replaced(doc, i, listOf(b.withText(b.text.removeSuffix("\n")), blank())).resetGap(i + 1, i + 2)
        return Edit(doc.copy(blocks = next), i + 1, 0)
    }

    /** Backspace at the very start of block [i]; null when there is nothing before it to act on. */
    fun backspaceAtStart(doc: EditorDoc, i: Int): Edit? {
        val b = doc.blocks[i]
        if (b.isNested) return outdent(doc, i)
        if (b.kind != BlockKind.Paragraph) {
            return if (b.kind == BlockKind.Rule) null else toggle(doc, i, b.kind, b.level, 0)
        }
        if (i == 0) return null
        val before = doc.blocks[i - 1]
        return when {
            before.kind == BlockKind.Rule || before.picture() != null -> {
                val next = doc.blocks.filterIndexed { k, _ -> k != i - 1 }.resetGap(i - 1)
                Edit(doc.copy(blocks = next), i - 1, 0)
            }
            before.kind == BlockKind.Code || before.kind == BlockKind.Table -> null
            else -> {
                val joined = before.edited(text = before.text + b.text)
                val next = replaced(doc, i - 1, listOf(joined)).filterIndexed { k, _ -> k != i }
                Edit(doc.copy(blocks = next), i - 1, before.text.length)
            }
        }
    }

    /** Make block [i] a [kind], or a paragraph again when it already is one. Following blocks keep their place. */
    fun toggle(doc: EditorDoc, i: Int, kind: BlockKind, level: Int = 1, caret: Int = 0): Edit {
        val b = doc.blocks[i]
        val target = if (b.kind == kind && (kind != BlockKind.Heading || b.level == level)) BlockKind.Paragraph else kind
        val changed = b.edited(kind = target, level = level, checked = false, lang = null)
        return Edit(doc.copy(blocks = replaced(doc, i, listOf(changed)).resetGap(i, i + 1)), i, caret.coerceAtMost(b.text.length))
    }

    /** A `/` command picked while the caret is [at] block [i]'s text, the typed `/word` being [trigger]. */
    fun slash(doc: EditorDoc, i: Int, caret: Int, trigger: Trigger, command: SlashCommand): Edit {
        val b = doc.blocks[i]
        val from = (caret - trigger.length).coerceAtLeast(0)
        val cleared = doc.copy(blocks = replaced(doc, i, listOf(b.withText(b.text.removeRange(from, caret.coerceAtMost(b.text.length))))))
        return when (command) {
            SlashCommand.Heading -> setKind(cleared, i, BlockKind.Heading, from, SLASH_HEADING_LEVEL)
            SlashCommand.Checklist -> setKind(cleared, i, BlockKind.Task, from)
            SlashCommand.CodeBlock -> setKind(cleared, i, BlockKind.Code, from)
            SlashCommand.Quote -> setKind(cleared, i, BlockKind.Quote, from)
            SlashCommand.Divider -> divider(cleared, i)
        }
    }

    private fun setKind(doc: EditorDoc, i: Int, kind: BlockKind, caret: Int, level: Int = 1): Edit {
        val b = doc.blocks[i]
        val changed = b.edited(kind = kind, level = level, checked = false, lang = null)
        return Edit(doc.copy(blocks = replaced(doc, i, listOf(changed)).resetGap(i, i + 1)), i, caret)
    }

    private fun divider(doc: EditorDoc, i: Int): Edit {
        val b = doc.blocks[i]
        val rule = EditorBlock(BlockKind.Rule, "")
        if (b.text.isBlank()) {
            val next = replaced(doc, i, listOf(rule, blank())).resetGap(i, i + 1, i + 2)
            return Edit(doc.copy(blocks = next), i + 1, 0)
        }
        val next = replaced(doc, i, listOf(b, rule, blank())).resetGap(i + 1, i + 2, i + 3)
        return Edit(doc.copy(blocks = next), i + 2, 0)
    }

    /** A mention picked for the typed `@word`: its [token] goes in, then a space. */
    fun mention(text: String, caret: Int, trigger: Trigger, token: String): Pair<String, Int> {
        val from = (caret - trigger.length).coerceAtLeast(0)
        val at = from + token.length + 1
        return text.substring(0, from) + token + " " + text.substring(caret.coerceAtMost(text.length)) to at
    }

    /** What typing the space of `# `, `- `, `1. `, `> `, ``` ``` `` or, in a bullet, `[ ] `, at the start of a block turns it into. */
    fun shortcut(doc: EditorDoc, i: Int, caret: Int): Edit? {
        val b = doc.blocks[i]
        if (b.kind == BlockKind.Bullet) {
            val box = CHECKBOX.find(b.text) ?: return null
            if (caret != box.value.length) return null
            val task = b.edited(kind = BlockKind.Task, checked = box.groupValues[1] != " ", text = b.text.substring(box.value.length))
            return Edit(doc.copy(blocks = replaced(doc, i, listOf(task)).resetGap(i, i + 1)), i, 0)
        }
        if (b.kind != BlockKind.Paragraph) return null
        val m = SHORTCUT.find(b.text) ?: return null
        if (caret != m.value.length) return null
        val sign = m.groupValues[1]
        val rest = b.text.substring(m.value.length)
        val changed = when {
            sign.startsWith("#") -> b.edited(kind = BlockKind.Heading, level = sign.length, text = rest)
            sign == "-" || sign == "*" -> b.edited(kind = BlockKind.Bullet, text = rest)
            sign.endsWith(".") -> b.edited(kind = BlockKind.Numbered, text = rest).copy(number = sign.dropLast(1).toIntOrNull())
            sign == ">" -> b.edited(kind = BlockKind.Quote, text = rest)
            else -> b.edited(kind = BlockKind.Code, lang = sign.removePrefix(FENCE).ifEmpty { null }, text = rest)
        }
        return Edit(doc.copy(blocks = replaced(doc, i, listOf(changed)).resetGap(i, i + 1)), i, 0)
    }

    /** Wrap the selection in [marker], or take the marker off when it is already wrapped. Returns the text and the new selection. */
    fun toggleMarker(text: String, start: Int, end: Int, marker: String): Triple<String, Int, Int> {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val m = marker.length
        val wrapped = s >= m && e + m <= text.length && text.substring(s - m, s) == marker && text.substring(e, e + m) == marker
        return if (wrapped) {
            Triple(text.removeRange(e, e + m).removeRange(s - m, s), s - m, e - m)
        } else {
            Triple(text.substring(0, s) + marker + text.substring(s, e) + marker + text.substring(e), s + m, e + m)
        }
    }

    /** Whether the checkbox of task block [i] flips. */
    fun check(doc: EditorDoc, i: Int, checked: Boolean): EditorDoc {
        val b = doc.blocks[i]
        return doc.copy(blocks = replaced(doc, i, listOf(b.edited(checked = checked))))
    }
}
