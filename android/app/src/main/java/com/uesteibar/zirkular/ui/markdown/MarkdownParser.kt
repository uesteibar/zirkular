package com.uesteibar.zirkular.ui.markdown

import com.uesteibar.zirkular.replica.fileIdOfUrl

/** A small Markdown subset: what agents and people write in issues and comments. The web's `markdown.ts`. */
sealed interface Inline {
    data class Text(val text: String) : Inline
    data object Br : Inline
    data class Strong(val children: List<Inline>) : Inline
    data class Em(val children: List<Inline>) : Inline
    data class Code(val text: String) : Inline
    data class Link(val href: String, val children: List<Inline>) : Inline
    /** A person or a project, by id: the reader looks the id up. */
    data class Mention(val id: String) : Inline
    data class IssueRef(val key: String) : Inline
    /** A picture or video of one of the issue's files; which one is told by the file's type. */
    data class File(val id: String, val alt: String) : Inline
}

enum class Align { Left, Center, Right }

sealed interface Block {
    data class Paragraph(val children: List<Inline>) : Block
    data class Heading(val level: Int, val children: List<Inline>) : Block
    /** [nested] is what sits under each item, in the order of [items]; empty when nothing does. */
    data class Bullets(val items: List<List<Inline>>, val nested: List<List<Block>> = emptyList()) : Block
    /** [start] is the number the first item was written with; the items count on from it. */
    data class Numbered(val items: List<List<Inline>>, val nested: List<List<Block>> = emptyList(), val start: Int = 1) : Block
    data class Quote(val children: List<Inline>) : Block
    data class Task(val checked: Boolean, val children: List<Inline>, val nested: List<Block> = emptyList())
    data class Tasks(val items: List<Task>) : Block
    data class Pre(val text: String, val lang: String? = null) : Block
    data object Rule : Block
    /** Every row has as many cells as [align] and [head]: what a row lacks is empty. A null [align] is the default. */
    data class Table(val align: List<Align?>, val head: List<List<Inline>>, val rows: List<List<List<Inline>>> = emptyList()) : Block
}

internal val SAFE_HREF = Regex("^(https?://|mailto:|/)", RegexOption.IGNORE_CASE)
private const val FENCE = "```"
private val BULLET = Regex("""^\s*[-*]\s+(.*)$""")
private val NUMBERED = Regex("""^\s*\d+[.)]\s+(.*)$""")
private val NUMBER_OF_MARKER = Regex("""^\s*(\d+)""")
private val TASK = Regex("""^\s*[-*]\s+\[([ xX])\]\s+(.*)$""")
private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
private val HEADING = Regex("""^(#{1,4})\s+(.*)$""")
private val QUOTE = Regex("""^>\s?(.*)$""")

// One alternative per inline form; the first that matches at the earliest position wins.
internal val INLINE = Regex(
    """@\{(\w+)\}|`([^`\n]+)`|\*\*(.+?)\*\*|(?<![*\w])\*(?!\s)(.+?)(?<!\s)\*(?![*\w])|\[([^\]\n]+)\]\(([^)\s]+)\)|""" +
        """(?<![\w-])([A-Z][A-Z0-9]{1,9}-\d+)(?![\w-])|!\[([^\]\n]*)\]\(([^)\s]+)\)|(?<!\w)([hH][tT][tT][pP][sS]?://[^\s<>"'`]+)""",
)

private val URL_PUNCTUATION = Regex("""[.,;:!?]$""")

/** A bare URL leaves its sentence punctuation and any unmatched closing paren in the surrounding text. */
internal fun trimUrl(raw: String): String {
    var url = raw
    while (true) {
        val next = url.replace(URL_PUNCTUATION, "")
        if (next != url) {
            url = next
            continue
        }
        if (url.endsWith(")") && url.count { it == ')' } > url.count { it == '(' }) {
            url = url.dropLast(1)
            continue
        }
        return url
    }
}

fun parseInline(src: String, autolink: Boolean = true): List<Inline> {
    val out = mutableListOf<Inline>()
    var rest = src
    while (rest.isNotEmpty()) {
        val m = INLINE.find(rest) ?: break
        if (m.range.first > 0) out += Inline.Text(rest.substring(0, m.range.first))
        var consumed = m.value.length
        val g = m.groups
        when {
            g[1] != null -> out += Inline.Mention(g[1]!!.value)
            g[2] != null -> out += Inline.Code(g[2]!!.value)
            g[3] != null -> out += Inline.Strong(parseInline(g[3]!!.value, autolink))
            g[4] != null -> out += Inline.Em(parseInline(g[4]!!.value, autolink))
            g[7] != null -> out += Inline.IssueRef(g[7]!!.value)
            g[9] != null -> out += image(m.value, g[8]!!.value, g[9]!!.value)
            g[10] != null -> if (!autolink) {
                out += Inline.Text(m.value)
            } else {
                val url = trimUrl(g[10]!!.value)
                consumed = url.length
                out += if (SAFE_HREF.containsMatchIn(url)) Inline.Link(url, listOf(Inline.Text(url))) else Inline.Text(url)
            }
            g[6] != null -> {
                val href = g[6]!!.value
                out += if (SAFE_HREF.containsMatchIn(href)) Inline.Link(href, unissue(parseInline(g[5]!!.value, false))) else Inline.Text(m.value)
            }
            else -> out += Inline.Text(m.value)
        }
        rest = rest.substring(m.range.first + consumed)
    }
    if (rest.isNotEmpty()) out += Inline.Text(rest)
    return merge(out)
}

/**
 * `![alt](url)` shows a picture only for one of our own files. Any other address stays a link the reader may follow:
 * nothing is fetched from a page the writer chose just because it was read.
 */
private fun image(whole: String, alt: String, url: String): Inline {
    fileIdOfUrl(url)?.let { return Inline.File(it, alt) }
    if (SAFE_HREF.containsMatchIn(url)) return Inline.Link(url, listOf(Inline.Text(alt.ifEmpty { url })))
    return Inline.Text(whole)
}

/** A link's label is not a place for another link: a key in it stays text. */
private fun unissue(parts: List<Inline>): List<Inline> = merge(parts.map { if (it is Inline.IssueRef) Inline.Text(it.key) else it })

/** Neighbouring plain text runs read as one. */
private fun merge(parts: List<Inline>): List<Inline> {
    val out = mutableListOf<Inline>()
    for (p in parts) {
        val last = out.lastOrNull()
        if (p is Inline.Text && last is Inline.Text) out[out.lastIndex] = Inline.Text(last.text + p.text) else out += p
    }
    return out
}

/** Lines of one paragraph, joined by hard breaks. */
private fun lines(src: List<String>): List<Inline> =
    src.flatMapIndexed { k, l -> if (k > 0) listOf(Inline.Br) + parseInline(l) else parseInline(l) }

/** A line indented this much further than an item's marker belongs to the item. The web's `markdown.ts`. */
private const val NEST_INDENT = 2
private const val TAB_WIDTH = 4

/** What the web editor writes for an item that has children and no text of its own. */
private const val EMPTY_ITEM = "&nbsp;"

private val INDENT = Regex("""^[ \t]*""")

private fun indentOf(line: String): Int = INDENT.find(line)!!.value.sumOf { c: Char -> if (c == '\t') TAB_WIDTH else 1 }

/** An item's own text, what is nested under it, and the last line it takes. */
private class Item(val children: List<Inline>, val nested: List<Block>, val end: Int)

/** The item whose marker is on line [at] and says [text]. */
private fun item(input: List<String>, at: Int, text: String, budget: Budget): Item {
    val inside = indentOf(input[at]) + NEST_INDENT
    var end = at
    var k = at + 1
    while (k < input.size && (input[k].isBlank() || indentOf(input[k]) >= inside)) {
        if (input[k].isNotBlank()) end = k
        k++
    }
    val children = if (text == EMPTY_ITEM) emptyList() else parseInline(text)
    val body = input.subList(at + 1, end + 1)
    if (body.isEmpty()) return Item(children, emptyList(), end)
    val depth = indentOf(body.first { it.isNotBlank() })
    val nested = parseWithin(budget, body.map { " ".repeat(maxOf(0, indentOf(it) - depth)) + it.replace(INDENT, "") })
    // A line of text right under the marker's line goes on with the item's own text.
    val first = nested.first()
    if (body.first().isBlank() || first !is Block.Paragraph) return Item(children, nested, end)
    return Item(children + Inline.Br + first.children, nested.drop(1), end)
}

/** The number a numbered line was written with. Called only on lines that [NUMBERED] matches. */
private fun numberOf(line: String): Int = NUMBER_OF_MARKER.find(line)!!.groupValues[1].toIntOrNull() ?: 1

private val DELIMITER_CELL = Regex("^:?-+:?$")

// A code span, an escaped pipe, a pipe that splits, or a run of anything else.
private val ROW_TOKEN = Regex("""`[^`]+`|\\\||\||[^`\\|]+|[\s\S]""")
private val BLOCK_STARTS = listOf(BULLET, NUMBERED, RULE, HEADING, QUOTE)

/** The cells of a table row, or null when no pipe splits the line. */
internal fun cellsOf(line: String): List<String>? {
    val cells = mutableListOf(StringBuilder())
    val tokens = ROW_TOKEN.findAll(line.trim()).map { it.value }.toList()
    for (token in tokens) {
        // `\|` is a pipe, in a code span too.
        if (token == "|") cells += StringBuilder() else cells.last().append(token.replace("\\|", "|"))
    }
    if (cells.size == 1) return null
    if (tokens.first() == "|") cells.removeAt(0)
    if (tokens.last() == "|") cells.removeLastOrNull()
    return cells.map { it.toString().trim() }
}

private fun alignOf(cell: String): Align? = when {
    cell.startsWith(':') && cell.endsWith(':') -> Align.Center
    cell.startsWith(':') -> Align.Left
    cell.endsWith(':') -> Align.Right
    else -> null
}

/** Whether [line], right under a table, is not one more row of it. */
internal fun endsTable(line: String): Boolean =
    !line.contains('|') || line.trim().startsWith(FENCE) || BLOCK_STARTS.any { it.containsMatchIn(line) }

/** A table as written: the cells of its header and body rows, and the last line it takes. */
internal class TableLines(val delimiter: List<String>, val head: List<String>, val rows: List<List<String>>, val end: Int) {
    /** A row with more cells than the header widens the table. */
    val width: Int = maxOf(head.size, rows.maxOfOrNull { it.size } ?: 0)
    val align: List<Align?> get() = List(width) { i -> delimiter.getOrNull(i)?.let(::alignOf) }
}

/** The table whose header is on line [at]. */
internal fun tableAt(input: List<String>, at: Int): TableLines? {
    // A line that is only a pipe has no cells, and a table with no columns would show nothing of it.
    val head = cellsOf(input[at])?.ifEmpty { null } ?: return null
    val delimiter = input.getOrNull(at + 1)?.let(::cellsOf) ?: return null
    if (delimiter.size != head.size || !delimiter.all(DELIMITER_CELL::matches)) return null
    val rows = mutableListOf<List<String>>()
    var end = at + 1
    while (end + 1 < input.size && !endsTable(input[end + 1])) {
        val line = input[++end]
        rows += cellsOf(line) ?: listOf(line.trim())
    }
    return TableLines(delimiter, head, rows, end)
}

// A bigger table is left as text: padding its rows would build far more cells than were written. The tables
// of one text share the cells, since a reader composes them all at once and runs out of memory.
internal const val MAX_COLUMNS = 50
internal const val MAX_CELLS = 5000

/** The cells the rest of a text may still spend on tables. */
private class Budget(var cells: Int = MAX_CELLS)

/**
 * The table, as wide as its longest row: GFM would drop the cells past the header, and a reader here never
 * hides text. Null when the table is over the limits or the budget, and all its lines are then text.
 */
private fun tableBlock(t: TableLines, budget: Budget): Block.Table? {
    val size = t.width * (t.rows.size + 1L)
    if (t.width > MAX_COLUMNS || size > budget.cells) return null
    budget.cells -= size.toInt()
    fun filled(row: List<String>) = List(t.width) { parseInline(row.getOrElse(it) { "" }) }
    return Block.Table(t.align, filled(t.head), t.rows.map(::filled))
}

/** A table as written, from line [start]. One that is not [drawn] is over the limits or the budget: all its lines are text. */
internal class FoundTable(val start: Int, val lines: TableLines, val drawn: Boolean)

/** The tables of a text that are in no list item and no quote, as the reader finds them. */
internal fun tablesIn(input: List<String>): List<FoundTable> = buildList { parseWithin(Budget(), input, ::add) }

/** [src] with each table turned into the words of its cells, for a text shown as one line. */
fun withoutTables(src: String): String {
    val input = src.lines()
    val out = mutableListOf<String>()
    var fenced = false
    var k = 0
    while (k < input.size) {
        val line = input[k]
        if (line.trim().startsWith(FENCE)) fenced = !fenced
        val table = if (fenced || BLOCK_STARTS.any { it.containsMatchIn(line) }) null else tableAt(input, k)
        if (table == null) {
            out += line
            k++
        } else {
            out += (listOf(table.head) + table.rows).map { it.joinToString(" ") }
            k = table.end + 1
        }
    }
    return out.joinToString("\n")
}

fun parseMarkdown(src: String): List<Block> = parseWithin(Budget(), src.replace(Regex("\r\n?"), "\n").split('\n'))

private fun parseWithin(budget: Budget, input: List<String>, onTable: (FoundTable) -> Unit = {}): List<Block> {
    val blocks = mutableListOf<Block>()
    var para = mutableListOf<String>()
    fun flush() {
        if (para.isNotEmpty()) blocks += Block.Paragraph(lines(para))
        para = mutableListOf()
    }

    var k = 0
    while (k < input.size) {
        val line = input[k]
        if (line.trim().startsWith(FENCE)) {
            flush()
            val lang = line.trim().removePrefix(FENCE).trim().split(Regex("\\s+")).first().ifEmpty { null }
            val body = mutableListOf<String>()
            k++
            while (k < input.size && !input[k].trim().startsWith(FENCE)) body += input[k++]
            blocks += Block.Pre(body.joinToString("\n"), lang)
            k++
            continue
        }
        if (line.isBlank()) {
            flush()
            k++
            continue
        }
        if (RULE.matches(line)) {
            flush()
            blocks += Block.Rule
            k++
            continue
        }
        HEADING.find(line)?.let { h ->
            flush()
            blocks += Block.Heading(h.groupValues[1].length, parseInline(h.groupValues[2]))
            k++
            continue
        }
        if (TASK.matches(line)) {
            flush()
            val items = mutableListOf<Block.Task>()
            while (k < input.size) {
                val t = TASK.find(input[k]) ?: break
                val read = item(input, k, t.groupValues[2], budget)
                items += Block.Task(t.groupValues[1] != " ", read.children, read.nested)
                k = read.end + 1
            }
            blocks += Block.Tasks(items)
            continue
        }
        val bullets = BULLET.matches(line)
        if (bullets || NUMBERED.matches(line)) {
            flush()
            val re = if (bullets) BULLET else NUMBERED
            val read = mutableListOf<Item>()
            while (k < input.size && !TASK.matches(input[k])) {
                val found = re.find(input[k]) ?: break
                read += item(input, k, found.groupValues[1], budget)
                k = read.last().end + 1
            }
            val items = read.map { it.children }
            val nested = if (read.all { it.nested.isEmpty() }) emptyList() else read.map { it.nested }
            blocks += if (bullets) Block.Bullets(items, nested) else Block.Numbered(items, nested, start = numberOf(line))
            continue
        }
        if (QUOTE.matches(line)) {
            flush()
            val body = mutableListOf<String>()
            while (k < input.size) {
                val q = QUOTE.find(input[k]) ?: break
                body += q.groupValues[1]
                k++
            }
            blocks += Block.Quote(lines(body))
            continue
        }
        val table = tableAt(input, k)
        if (table == null) {
            para += line
            k++
            continue
        }
        val block = tableBlock(table, budget)
        onTable(FoundTable(k, table, drawn = block != null))
        if (block == null) {
            // An over-sized table is taken whole, so no later line of it starts a smaller one.
            para += input.subList(k, table.end + 1)
        } else {
            flush()
            blocks += block
        }
        k = table.end + 1
    }
    flush()
    return blocks
}
