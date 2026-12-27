package com.uesteibar.zirkular.ui.duewords

import java.text.Normalizer

/* web/src/ui/dueWords/tokens.ts, ported one to one. */

/**
 * A piece of the text and where it stands, in UTF-16 units. [glued]: nothing, not even a space, parts it from the one
 * before. [capital]: written with a capital first letter, which folding takes away.
 */
internal data class Token(val kind: Kind, val text: String, val from: Int, val to: Int, val glued: Boolean, val capital: Boolean)

internal enum class Kind { Word, Number, Date, Sign, Opaque }

private const val OPAQUE = '\ufffc'

/**
 * What the web's `\s` is. Spelled out: the phone's regular expressions and the test machine's do not agree on `\s`, and
 * neither takes a no-break space for the web's.
 */
internal const val SPACE = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

private val SPACE_ONLY = Regex("[$SPACE]")

/** What the web's `trim` takes off. */
internal fun isSpace(c: Char): Boolean = SPACE_ONLY.matches(c.toString())

/** Code, links and quotes: nothing in them is a plan of the writer. Code still being typed has no end yet. */
private val NOT_PROSE = Regex(
    "```[\\s\\S]*?(?:```|$(?![\\s\\S]))|`[^`\\n]*(?:`|$)|(?:https?://|www\\.)[^$SPACE]+|\\]\\([^)\\n]*\\)|\"[^\"\\n]*\"|“[^”\\n]*”|«[^»\\n]*»|‘[^’\\n]*’|(?<![\\p{L}\\p{N}])'[^'\\n]*'(?![\\p{L}\\p{N}])|^>.*$",
    RegexOption.MULTILINE,
)
private val PIECE = Regex("(\ufffc+)|([0-9]{4}-[0-9]{2}-[0-9]{2})|([0-9]+(?:[.,:][0-9]+)*)|(\\p{L}[\\p{L}\\p{M}]*)|([^$SPACE])")

/** The groups of [PIECE], in their order. */
private val PIECE_KINDS = listOf(Kind.Opaque, Kind.Date, Kind.Number, Kind.Word, Kind.Sign)
private val MARKS = Regex("\\p{M}")

/** Lower case and no accents: "Miércoles" and "miercoles" are one word. */
internal fun fold(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

/** The pieces of each line: no due date runs over the end of one. */
internal fun linesOf(text: String): List<List<Token>> {
    var start = 0
    return NOT_PROSE.replace(text) { said -> String(CharArray(said.value.length) { if (said.value[it] == '\n') '\n' else OPAQUE }) }
        .split('\n')
        .map { line -> piecesOf(line, start).also { start += line.length + 1 } }
}

private fun piecesOf(line: String, start: Int): List<Token> {
    var end = -1
    return PIECE.findAll(line).map { m ->
        val group = PIECE_KINDS.indices.first { m.groups[it + 1] != null }
        val kind = PIECE_KINDS[group]
        val raw = m.value
        val from = start + m.range.first
        val text = if (kind == Kind.Word) fold(raw) else raw
        val token = Token(kind, text, from, from + raw.length, glued = from == end, capital = raw.first().isUpperCase())
        end = token.to
        token
    }.toList()
}

/** The word at [i], when it stands on its own. */
internal fun wordAt(tokens: List<Token>, i: Int): String? {
    val t = tokens.getOrNull(i) ?: return null
    return if (t.kind == Kind.Word && !(t.glued && joins(tokens[i - 1]))) t.text else null
}

private fun joins(t: Token) = t.kind == Kind.Word || t.kind == Kind.Number

/** What is written right after the piece before [i], as the "th" of "5th". */
internal fun suffixAt(tokens: List<Token>, i: Int): String? = tokens.getOrNull(i)?.takeIf { it.kind == Kind.Word && it.glued }?.text

internal fun signAt(tokens: List<Token>, i: Int, sign: String): Boolean = tokens.getOrNull(i).let { it?.kind == Kind.Sign && it.text == sign }

private val SHORT_NUMBER = Regex("^[0-9]{1,3}$")

/** A whole number of one to three digits. */
internal fun numberAt(tokens: List<Token>, i: Int): Int? =
    tokens.getOrNull(i)?.takeIf { it.kind == Kind.Number && SHORT_NUMBER.matches(it.text) }?.text?.toInt()

/** Phrases by their words, the longest first: "due by" before "due". */
internal data class Phrase<T>(val words: List<String>, val means: T)

internal fun <T> phrases(vararg table: Pair<T, String>): List<Phrase<T>> =
    table.flatMap { (means, said) -> said.split('|').map { Phrase(it.trim().split(' '), means) } }.sortedByDescending { it.words.size }

internal data class Found<T>(val means: T, val end: Int)

/** The longest phrase that starts at [i], and the piece after it. */
internal fun <T> phraseAt(tokens: List<Token>, i: Int, table: List<Phrase<T>>): Found<T>? {
    if (wordAt(tokens, i) == null) return null
    val found = table.firstOrNull { p -> p.words.withIndex().all { (k, w) -> wordAt(tokens, i + k) == w } } ?: return null
    return Found(found.means, i + found.words.size)
}

/** Signs that make one name of what they touch: a path, an address, a tag, a file, a call. */
private val JOINS_BEFORE = "_/@#.'’-=<$&`\"“«\\".map(Char::toString).toSet()
private val JOINS_AFTER = "_/@'’-=>(%`\"'".map(Char::toString).toSet()

internal fun startsClean(tokens: List<Token>, i: Int): Boolean {
    if (!tokens[i].glued) return true
    val before = tokens[i - 1]
    return before.kind == Kind.Sign && before.text !in JOINS_BEFORE
}

internal fun endsClean(tokens: List<Token>, end: Int): Boolean {
    val after = tokens.getOrNull(end)
    if (after == null || !after.glued) return true
    if (after.kind != Kind.Sign) return false
    if (after.text in JOINS_AFTER) return false
    // "friday.ts" is a file; "friday." ends a sentence.
    val next = tokens.getOrNull(end + 1)
    return !(after.text == "." && next != null && next.glued && next.kind != Kind.Sign)
}
