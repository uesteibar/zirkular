package com.uesteibar.zirkular.ui.duewords

/* web/src/ui/dueWords/titleWithout.ts, ported one to one. */

/** Signs that joined the words to the rest, and join nothing once the words are gone. */
private const val HANGING = "$SPACE,;:–—\\-"
private val HANGING_END = Regex("[$HANGING]+\\z")
private val HANGING_START = Regex("^[$HANGING.!?…]+")
private val OPENS_WITH_SIGN = Regex("^[$SPACE]*[,;:.!?…–—-]")
private val BRACKETS = setOf("()", "[]", "{}")
private val SAYS_SOMETHING = Regex("[\\p{L}\\p{N}]")

/** The title as it is sent, without the words that set a date or a repeat. A title that is only those words stays as typed. */
fun titleWithout(title: String, words: Place): String {
    var before = title.substring(0, words.from)
    var after = title.substring(words.to)
    if (before.takeLast(1) + after.take(1) in BRACKETS) {
        before = before.dropLast(1)
        after = after.drop(1)
    }
    if (after.all(::isSpace) || OPENS_WITH_SIGN.containsMatchIn(after)) before = before.replace(HANGING_END, "")
    before = before.trimEnd(::isSpace)
    if (before.all(::isSpace)) after = after.replace(HANGING_START, "")
    val gap = if (before.isNotEmpty() && after.firstOrNull()?.let(::isSpace) == true) " " else ""
    val left = (before + gap + after.trimStart(::isSpace)).replace(HANGING_END, "").trim(::isSpace)
    return if (SAYS_SOMETHING.containsMatchIn(left)) left else title.trim(::isSpace)
}
