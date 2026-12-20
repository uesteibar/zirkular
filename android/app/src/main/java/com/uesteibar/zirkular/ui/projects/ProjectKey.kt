package com.uesteibar.zirkular.ui.projects

/*
 * Project key rules, mirroring `web/src/shell/projectKey.ts` and `web/src/shell/ProjectDialogs.tsx`.
 */

const val KEY_MIN = 2
const val KEY_MAX = 5

private val NON_LETTERS = Regex("[^a-zA-Z]")
private val WORD_SPLIT = Regex("[^a-zA-Z]+")

/** Letters only, uppercase, at most [KEY_MAX]. */
fun cleanKey(text: String): String =
    text.replace(NON_LETTERS, "").uppercase().take(KEY_MAX)

/** The initials of a name with several words, else its first letters: "Zirkular" -> "ZIR". */
fun suggestKey(name: String): String {
    val words = name.split(WORD_SPLIT).filter { it.isNotEmpty() }
    val initials = if (words.size > 1) {
        words.joinToString("") { it[0].toString() }
    } else {
        words.firstOrNull().orEmpty().take(3)
    }
    return cleanKey(initials)
}

fun validKey(key: String): Boolean = key.length in KEY_MIN..KEY_MAX

/** The web's key note under the key field. */
fun projectKeyNote(key: String): String {
    val sample = key.ifEmpty { "KEY" }
    return "$KEY_MIN to $KEY_MAX letters. Issues are numbered from it ($sample-1). It cannot be changed later."
}

/**
 * Returns the key validation message to highlight as an error when the user has entered a name or
 * edited the key and the resulting key is not valid (`< 2` or `> 5` letters).
 */
fun projectKeyError(name: String, typedKey: String?): String? {
    val key = typedKey ?: suggestKey(name)
    val touched = typedKey != null || name.isNotBlank()
    return if (touched && !validKey(key)) projectKeyNote(key) else null
}
