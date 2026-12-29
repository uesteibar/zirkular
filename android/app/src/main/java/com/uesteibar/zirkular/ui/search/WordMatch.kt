package com.uesteibar.zirkular.ui.search

import com.uesteibar.zirkular.ui.duewords.SPACE
import java.text.Normalizer

/*
 * web/src/shell/wordMatch.ts, ported one to one. A term matches a text as a chain of word starts, in order
 * ("zirkmcp" = Zirk|ular + MCP), or as a plain substring. Every term has to match, in any order. Accents and case
 * do not count. `android/parity/word-search.json` holds both to one list.
 */

/** A word of a text, folded, and where it starts in the folded text. */
private class Word(val at: Int, val text: String)

private val MARKS = Regex("\\p{M}")

/** Without accents, case kept: the words of a text are found before its capitals go. */
private fun bare(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "")

/** Words split on punctuation, camelCase and letter/digit borders. */
private val WORD = Regex("\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|\\p{N}+|\\p{L}+")

private fun wordsOf(text: String): List<Word> = WORD.findAll(text).map { Word(it.range.first, it.value.lowercase()) }.toList()

/** A term as typed, and its letters and digits alone, which the chain is made of. */
private class Term(val typed: String, val letters: String)

private val SPACES = Regex("[$SPACE]+")
private val SIGNS = Regex("[^\\p{L}\\p{N}]")

private fun termsOf(query: String): List<Term> =
    bare(query).lowercase().split(SPACES).filter { it.isNotEmpty() }.map { Term(it, it.replace(SIGNS, "").ifEmpty { it }) }

/** Whether the letters are all there, in order. A chain and a substring both need it, and it costs far less. */
private fun within(letters: String, text: String): Boolean {
    var at = -1
    for (letter in letters) {
        at = text.indexOf(letter, at + 1)
        if (at < 0) return false
    }
    return true
}

private fun sharedStart(word: String, term: String, from: Int): Int {
    var n = 0
    while (n < word.length && from + n < term.length && word[n] == term[from + n]) n++
    return n
}

/** Long pieces, adjacent words and early words win; every extra piece costs. [skipped] counts from the previous piece. */
private fun pieceScore(word: String, length: Int, first: Boolean, skipped: Int): Double {
    val far = minOf(skipped, 8)
    return length * length * 4 - 10 - (if (first) far * 0.5 else far.toDouble()) + (if (length == word.length) 3 else 0)
}

private const val NONE = Double.NEGATIVE_INFINITY

/** A piece apart from the one before needs two letters, and after a single letter there is none. The first may be anywhere. */
private fun shortestPiece(next: Boolean, tight: Boolean): Int = when {
    next -> 1
    tight -> Int.MAX_VALUE
    else -> 2
}

/** The best scores of one term as a chain of word starts over [words]. */
private class Chain(private val term: String, private val words: List<Word>) {
    private val known = HashMap<Int, Double>()

    /** [tight]: the last piece was one letter. Single letters scattered over a title are noise: they only count next to their neighbour. */
    fun rest(i: Int, from: Int, tight: Boolean): Double {
        if (i == term.length) return 0.0
        val id = (i * (words.size + 1) + from) * 2 + if (tight) 1 else 0
        known[id]?.let { return it }
        var best = NONE
        for (k in from until words.size) {
            val word = words[k].text
            val least = shortestPiece(i == 0 || k == from, tight)
            for (length in sharedStart(word, term, i) downTo least) {
                best = maxOf(best, rest(i + length, k + 1, length == 1) + pieceScore(word, length, i == 0, k - from))
            }
        }
        known[id] = best
        return best
    }
}

/** The score of the term as a plain substring, lower inside a word than at its start, or [NONE] when it is not there. */
private fun substringScore(term: String, text: String, words: List<Word>): Double {
    val at = text.indexOf(term)
    if (at < 0) return NONE
    val atStart = words.any { it.at == at }
    return term.length * term.length * 4 - 10 - (if (atStart) 0 else 12) - minOf(at / 20.0, 4.0)
}

/** How well the text matches all the terms, or null when one does not. Higher is better; no terms match everything alike. */
private fun score(terms: List<Term>, text: String): Double? {
    val kept = bare(text)
    val folded = kept.lowercase()
    if (!terms.all { within(it.letters, folded) }) return null
    val words = wordsOf(kept)
    var total = 0.0
    for (term in terms) {
        val best = maxOf(
            Chain(term.letters, words).rest(0, 0, false),
            substringScore(term.letters, folded, words),
            substringScore(term.typed, folded, words),
        )
        if (best == NONE) return null
        total += best
    }
    return total
}

/** The items the query matches, the best first. Those that match alike keep the order they came in. */
fun <T> bestMatches(items: List<T>, query: String, textOf: (T) -> String): List<T> {
    val terms = termsOf(query)
    return items.mapNotNull { item -> score(terms, textOf(item))?.let { item to it } }
        .sortedByDescending { it.second }
        .map { it.first }
}

private fun plain(text: String): String = text.lowercase().replace(SIGNS, "")

/** Whether the query is this issue's key, with or without its dash, or its number alone. */
fun namesKey(query: String, key: String): Boolean {
    val q = plain(query)
    return q == plain(key) || q == key.substringAfter('-')
}
