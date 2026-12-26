package com.uesteibar.zirkular.ui.editor

enum class TriggerKind { Mention, Slash }

/** What the caret is in the middle of typing: [length] counts the characters it takes before the caret, the sign included. */
data class Trigger(val kind: TriggerKind, val query: String, val length: Int)

private val MENTION = Regex("""(?:^|\s)@([\w-]*)$""")
private val SLASH = Regex("""(?:^|\s)/(\w*)$""")

/** Stands for an atom in the text before the caret, so that its characters are not read as typing. */
const val ATOM_STAND_IN = '\uFFFC'

/** The `@word` or `/word` that the text before the caret ends in, if any (the web's `triggerAt`). */
fun triggerAt(before: String): Trigger? {
    MENTION.find(before)?.let { return Trigger(TriggerKind.Mention, it.groupValues[1], it.groupValues[1].length + 1) }
    SLASH.find(before)?.let { return Trigger(TriggerKind.Slash, it.groupValues[1], it.groupValues[1].length + 1) }
    return null
}

/** The trigger at [caret] of a block's raw text; none inside code or with atoms standing in the word. A cell has no block commands. */
fun triggerIn(block: EditorBlock, caret: Int): Trigger? {
    if (block.kind == BlockKind.Code || block.kind == BlockKind.Rule) return null
    val upto = block.text.substring(0, caret.coerceIn(0, block.text.length))
    val spans = scanInline(upto).filter { it.isAtom }
    val flat = StringBuilder(upto)
    spans.sortedByDescending { it.start }.forEach { flat.replace(it.start, it.end, ATOM_STAND_IN.toString()) }
    return triggerAt(flat.toString())?.takeUnless { block.kind == BlockKind.Cell && it.kind == TriggerKind.Slash }
}
