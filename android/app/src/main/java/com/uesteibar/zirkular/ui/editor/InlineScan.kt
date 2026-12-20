package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.replica.fileIdOfUrl
import com.uesteibar.zirkular.ui.markdown.INLINE
import com.uesteibar.zirkular.ui.markdown.SAFE_HREF
import com.uesteibar.zirkular.ui.markdown.trimUrl

enum class SpanKind { Strong, Em, Code, Link, Url, Mention, Issue, File }

/**
 * One inline form found in a block's raw text. The text between [start] and [end] is drawn without its
 * markers: `open` characters at the start and `close` at the end are the Markdown that makes it.
 * An atom (a mention, a picture) is drawn as one piece and kept or deleted whole.
 */
data class InlineSpan(
    val start: Int,
    val end: Int,
    val kind: SpanKind,
    val open: Int = 0,
    val close: Int = 0,
    /** A mention's id, an issue's key, a picture's alt text, a link's address. */
    val value: String = "",
) {
    val isAtom: Boolean get() = kind == SpanKind.Mention || kind == SpanKind.File
}

/** The inline forms of [text], as the reader reads them (`parseInline`), nested ones included, in order of position. */
fun scanInline(text: String): List<InlineSpan> = buildList { scan(text, 0, autolink = true, this) }

private const val STRONG_MARK = 2
private const val EM_MARK = 1
private const val CODE_MARK = 1
private const val LINK_OPEN = 1
private const val LINK_MID = "](".length

private fun scan(text: String, base: Int, autolink: Boolean, out: MutableList<InlineSpan>) {
    var at = 0
    while (at <= text.length) {
        val m = INLINE.find(text, at) ?: return
        val g = m.groups
        val start = base + m.range.first
        var end = base + m.range.last + 1
        when {
            g[1] != null -> out += InlineSpan(start, end, SpanKind.Mention, value = g[1]!!.value)
            g[2] != null -> out += InlineSpan(start, end, SpanKind.Code, CODE_MARK, CODE_MARK)
            g[3] != null -> {
                out += InlineSpan(start, end, SpanKind.Strong, STRONG_MARK, STRONG_MARK)
                scan(g[3]!!.value, start + STRONG_MARK, autolink, out)
            }
            g[4] != null -> {
                out += InlineSpan(start, end, SpanKind.Em, EM_MARK, EM_MARK)
                scan(g[4]!!.value, start + EM_MARK, autolink, out)
            }
            g[7] != null -> out += InlineSpan(start, end, SpanKind.Issue, value = g[7]!!.value)
            g[9] != null -> if (fileIdOfUrl(g[9]!!.value) != null) out += InlineSpan(start, end, SpanKind.File, value = g[8]!!.value)
            g[10] != null -> if (autolink) {
                val url = trimUrl(g[10]!!.value)
                end = start + url.length
                if (SAFE_HREF.containsMatchIn(url)) out += InlineSpan(start, end, SpanKind.Url, value = url)
            }
            g[6] != null -> if (SAFE_HREF.containsMatchIn(g[6]!!.value)) {
                out += InlineSpan(start, end, SpanKind.Link, LINK_OPEN, LINK_MID + g[6]!!.value.length + 1, g[6]!!.value)
                scan(g[5]!!.value, start + LINK_OPEN, false, out)
            }
        }
        at = maxOf(end - base, m.range.first + 1)
    }
}

/** The atom that [offset] is inside of (not at its edges), if any: a caret there has to move out. */
fun atomAround(spans: List<InlineSpan>, offset: Int): InlineSpan? = spans.firstOrNull { it.isAtom && offset > it.start && offset < it.end }
