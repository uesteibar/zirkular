package com.uesteibar.zirkular.replica

/** Longest project key, as the server's `project_key` allows it. Same rule as `src/mentions.rs`. */
private const val MAX_PROJECT_KEY_CHARS = 8
private const val MIN_PROJECT_KEY_CHARS = 2
private const val KEY_SEPARATOR = '-'.code
private const val UNDERSCORE = '_'.code

private fun isUpper(c: Int) = c in 'A'.code..'Z'.code

private fun isDigit(c: Int) = c in '0'.code..'9'.code

private val NUMBER_TYPES = setOf(Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt())

/** A character that makes a key part of a longer word: a letter or number of any script, `_` or `-`. */
private fun isGlue(c: Int?) =
    c != null && (Character.isLetter(c) || Character.getType(c) in NUMBER_TYPES || c == UNDERSCORE || c == KEY_SEPARATOR)

/**
 * The distinct issue keys in `text`, in order of first appearance. A key is a project key, a dash
 * and a number that stands alone: `XZIR-1` and `ZIR-1-2` name nothing.
 */
fun issueKeys(text: String): List<String> {
    val chars = text.codePoints().toArray()
    val keys = mutableListOf<String>()
    var at = 0
    while (at < chars.size) {
        if (!isUpper(chars[at]) || (at > 0 && isGlue(chars[at - 1]))) {
            at += 1
            continue
        }
        var end = at
        while (end < chars.size && (isUpper(chars[end]) || isDigit(chars[end]))) end += 1
        val prefixLen = end - at
        val digitsFrom = end + 1
        var digitsTo = digitsFrom
        while (digitsTo < chars.size && isDigit(chars[digitsTo])) digitsTo += 1
        val wellFormed = prefixLen in MIN_PROJECT_KEY_CHARS..MAX_PROJECT_KEY_CHARS &&
            chars.getOrNull(end) == KEY_SEPARATOR &&
            digitsTo > digitsFrom &&
            !isGlue(chars.getOrNull(digitsTo))
        if (wellFormed) {
            val key = String(chars, at, digitsTo - at)
            if (key !in keys) keys += key
        }
        at = maxOf(end, at + 1)
    }
    return keys
}
