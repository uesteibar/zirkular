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

sealed interface Block {
    data class Paragraph(val children: List<Inline>) : Block
    data class Heading(val level: Int, val children: List<Inline>) : Block
    data class Bullets(val items: List<List<Inline>>) : Block
    data class Numbered(val items: List<List<Inline>>) : Block
    data class Quote(val children: List<Inline>) : Block
    data class Task(val checked: Boolean, val children: List<Inline>)
    data class Tasks(val items: List<Task>) : Block
    data class Pre(val text: String, val lang: String? = null) : Block
    data object Rule : Block
}

internal val SAFE_HREF = Regex("^(https?://|mailto:|/)", RegexOption.IGNORE_CASE)
private const val FENCE = "```"
private val BULLET = Regex("""^\s*[-*]\s+(.*)$""")
private val NUMBERED = Regex("""^\s*\d+[.)]\s+(.*)$""")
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

fun parseMarkdown(src: String): List<Block> {
    val blocks = mutableListOf<Block>()
    val input = src.replace(Regex("\r\n?"), "\n").split('\n')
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
                items += Block.Task(t.groupValues[1] != " ", parseInline(t.groupValues[2]))
                k++
            }
            blocks += Block.Tasks(items)
            continue
        }
        val bullets = BULLET.matches(line)
        if (bullets || NUMBERED.matches(line)) {
            flush()
            val re = if (bullets) BULLET else NUMBERED
            val items = mutableListOf<List<Inline>>()
            while (k < input.size) {
                val item = re.find(input[k]) ?: break
                items += parseInline(item.groupValues[1])
                k++
            }
            blocks += if (bullets) Block.Bullets(items) else Block.Numbered(items)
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
        para += line
        k++
    }
    flush()
    return blocks
}
