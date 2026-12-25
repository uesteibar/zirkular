package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.fileMarkdown
import com.uesteibar.zirkular.replica.mediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Every field starts with this invisible mark, so that Backspace at the start of a block is a real edit
 * (it deletes the mark) on every keyboard, instead of nothing at all.
 */
const val FIELD_LEAD = '\u200B'
internal const val LEAD = FIELD_LEAD.toString()

/** What the caret is typing right now: the `@` or `/` word, and the block it is in. */
data class ActiveTrigger(val blockId: Long, val trigger: Trigger, val caret: Int)

/** Where the caret goes once the block with [blockId] is on screen. [nonce] makes every request new. */
data class FocusRequest(val blockId: Long, val caret: Int, val nonce: Long)

/** A snapshot of the focused block and caret offset so a picker can return focus to the same spot. */
data class SavedCaret(val blockId: Long, val caret: Int)

/** A picture on its way up: shown where it will land, and never part of the Markdown. */
data class Upload(val token: Long, val name: String, val afterBlockId: Long?)

/**
 * The text being edited: the blocks, the field of each, who has the caret and what is being typed.
 * [onChange] gets the Markdown whenever the writer changed it (never when it was only loaded).
 */
class EditorState(initial: String, private val scope: CoroutineScope) {
    var doc by mutableStateOf(shown(EditorDoc.parse(initial)))
        private set
    var focusedId by mutableStateOf<Long?>(null)
        private set
    var trigger by mutableStateOf<ActiveTrigger?>(null)
        private set
    var focusRequest by mutableStateOf<FocusRequest?>(null)
        private set
    val uploads = mutableStateListOf<Upload>()

    /** Pictures this editor uploaded, by file id: a file nobody holds yet (a new issue's) is not in the replica to be drawn from. */
    val uploaded = mutableStateMapOf<String, IssueFile>()

    var onChange: (String) -> Unit = {}
    var onBlur: () -> Unit = {}

    private val fields = HashMap<Long, TextFieldState>()
    private var nonce = 0L
    private var tokens = 0L
    private var lastMarkdown = doc.toMarkdown()

    val isFocused: Boolean get() = focusedId != null
    val isUploading: Boolean get() = uploads.isNotEmpty()
    val markdown: String get() = doc.toMarkdown()
    val isEmpty: Boolean get() = doc.blocks.all { it.isBlankParagraph || (it.kind == BlockKind.Paragraph && it.text.isBlank()) }

    fun field(block: EditorBlock): TextFieldState =
        fields.getOrPut(block.id) { TextFieldState(LEAD + block.text, TextRange(LEAD.length + block.text.length)) }

    private fun indexOf(id: Long?): Int = doc.blocks.indexOfFirst { it.id == id }

    private fun raw(id: Long): String? = fields[id]?.text?.toString()?.removePrefix(LEAD)

    private fun caretOf(id: Long): Int {
        val state = fields[id] ?: return 0
        return (state.selection.end - LEAD.length).coerceIn(0, (state.text.length - LEAD.length).coerceAtLeast(0))
    }

    /**
     * The Markdown the writer sees is [markdown], whatever came from outside; a change already shown is not loaded
     * again. With the caret in the text, it stays in the block at the same place.
     */
    fun load(markdown: String) = load(markdown, fromEnd = false)

    /**
     * [load] for a text that ends in what the editor holds: the caret stays in what was typed, counted from the
     * end. With nothing typed it goes to the end.
     */
    fun loadBefore(markdown: String) = load(markdown, fromEnd = true)

    private fun load(markdown: String, fromEnd: Boolean) {
        if (markdown == lastMarkdown || markdown == doc.toMarkdown()) return
        lastMarkdown = markdown
        val had = focusedId
        val old = indexOf(had)
        val typed = !isEmpty
        val caret = had?.let(::caretOf)
        val behind = doc.blocks.size - old
        val next = shown(EditorDoc.parse(markdown))
        // The block that takes the caret keeps the old one's id, and with it its field on screen.
        val at = when {
            !fromEnd -> old
            typed -> (next.blocks.size - behind).coerceAtLeast(0)
            else -> next.blocks.lastIndex
        }
        val keep = if (had == null || old < 0) null else next.blocks.getOrNull(at)?.takeIf { it.typeable } ?: next.blocks.last()
        doc = if (keep == null) next else next.copy(blocks = next.blocks.map { if (it === keep) it.copy(id = had!!) else it })
        syncFields()
        trigger = null
        if (keep == null) return
        val to = if (fromEnd && typed) caret!!.coerceAtMost(keep.text.length) else keep.text.length
        focusRequest = FocusRequest(had!!, to, ++nonce)
    }

    private val EditorBlock.typeable: Boolean get() = kind != BlockKind.Rule && picture() == null

    fun focusChanged(id: Long, focused: Boolean) {
        if (focused) {
            focusedId = id
            return
        }
        if (focusedId == id) {
            focusedId = null
            trigger = null
            onBlur()
        }
    }

    /** The field of [id] changed, in text or in selection. */
    fun fieldChanged(id: Long) {
        val i = indexOf(id)
        val text = raw(id) ?: return
        if (i < 0) return
        val caret = caretOf(id)
        if (text != doc.blocks[i].text) {
            doc = doc.copy(blocks = doc.blocks.mapIndexed { k, b -> if (k == i) b.withText(text) else b })
            val typed = EditorOps.shortcut(doc, i, caret)
            if (typed != null) {
                apply(typed)
                return
            }
            commit()
        }
        val state = fields[id] ?: return
        trigger = if (focusedId == id && state.selection.collapsed) {
            triggerIn(doc.blocks[i], caret)?.let { ActiveTrigger(id, it, caret) }
        } else {
            null
        }
    }

    fun requestEnter(id: Long, caret: Int) {
        scope.launch {
            val i = indexOf(id)
            if (i >= 0) apply(EditorOps.enter(doc, i, caret))
        }
    }

    fun requestBackspace(id: Long) {
        scope.launch {
            val i = indexOf(id)
            if (i >= 0) EditorOps.backspaceAtStart(doc, i)?.let { apply(it) }
        }
    }

    fun toggle(kind: BlockKind, level: Int = 1) {
        val id = focusedId ?: return
        val i = indexOf(id)
        if (i >= 0) apply(EditorOps.toggle(doc, i, kind, level, caretOf(id)))
    }

    fun check(id: Long, checked: Boolean) {
        val i = indexOf(id)
        if (i < 0) return
        doc = EditorOps.check(doc, i, checked)
        commit()
    }

    fun slash(command: SlashCommand) {
        val active = trigger ?: return
        val i = indexOf(active.blockId)
        if (i >= 0) apply(EditorOps.slash(doc, i, active.caret, active.trigger, command))
    }

    fun mention(token: String) {
        val active = trigger ?: return
        val i = indexOf(active.blockId)
        if (i < 0) return
        val (text, caret) = EditorOps.mention(doc.blocks[i].text, active.caret, active.trigger, token)
        setText(i, text, caret)
    }

    /** Types an `@` where the caret is, which opens the finder. */
    fun typeAt() {
        val id = focusedId ?: return
        val i = indexOf(id)
        if (i < 0 || doc.blocks[i].kind == BlockKind.Code) return
        val text = doc.blocks[i].text
        val at = caretOf(id)
        val spaced = at > 0 && !text[at - 1].isWhitespace()
        val insert = if (spaced) " @" else "@"
        setText(i, text.substring(0, at) + insert + text.substring(at), at + insert.length)
    }

    /** Bold, italic or code around the selection of the focused block. */
    fun mark(marker: String) {
        val id = focusedId ?: return
        val i = indexOf(id)
        val state = fields[id] ?: return
        if (i < 0 || doc.blocks[i].kind == BlockKind.Code) return
        val text = doc.blocks[i].text
        val (next, from, to) = EditorOps.toggleMarker(
            text,
            state.selection.start - LEAD.length,
            state.selection.end - LEAD.length,
            marker,
        )
        setText(i, next, from, to)
    }

    private fun setText(i: Int, text: String, caret: Int, caretEnd: Int = caret) {
        val b = doc.blocks[i]
        doc = doc.copy(blocks = doc.blocks.mapIndexed { k, x -> if (k == i) x.withText(text) else x })
        syncFields()
        fields[b.id]?.edit { selection = TextRange(LEAD.length + caret, LEAD.length + caretEnd) }
        focusRequest = FocusRequest(b.id, caret, ++nonce)
        commit()
    }

    private fun apply(edit: Edit) {
        doc = shown(edit.doc)
        syncFields()
        val target = doc.blocks[edit.focus.coerceIn(0, doc.blocks.lastIndex)]
        focusRequest = FocusRequest(target.id, edit.caret, ++nonce)
        trigger = null
        commit()
    }

    /** Puts the caret at the end of the text, as a tap below it does. */
    fun focusEnd() {
        val last = doc.blocks.lastOrNull() ?: return
        focusRequest = FocusRequest(last.id, last.text.length, ++nonce)
    }

    /** Captures the currently focused block and caret offset, or null when this editor is unfocused. */
    fun captureCaret(): SavedCaret? {
        val id = focusedId ?: return null
        return SavedCaret(id, caretOf(id))
    }

    /** Returns focus to a previously captured block and caret (or the end if that block is gone). */
    fun restoreCaret(saved: SavedCaret) {
        if (indexOf(saved.blockId) >= 0) {
            focusRequest = FocusRequest(saved.blockId, saved.caret, ++nonce)
        } else {
            focusEnd()
        }
    }

    fun clearFocusRequest(request: FocusRequest) {
        if (focusRequest == request) focusRequest = null
    }

    /** The fields hold what the blocks hold; fields of blocks that are gone are dropped. */
    private fun syncFields() {
        val ids = doc.blocks.map { it.id }.toSet()
        fields.keys.retainAll(ids)
        doc.blocks.forEach { b ->
            val state = fields[b.id] ?: return@forEach
            if (state.text.toString().removePrefix(LEAD) != b.text) {
                state.edit {
                    replace(0, length, LEAD + b.text)
                    selection = TextRange(LEAD.length + b.text.length)
                }
            }
        }
    }

    private fun commit() {
        val now = doc.toMarkdown()
        if (now == lastMarkdown) return
        lastMarkdown = now
        onChange(now)
    }

    /** A picture is being uploaded: a stand-in shows after the block that has the caret. */
    fun beginUpload(name: String): Long {
        val token = ++tokens
        val at = focusedId ?: doc.blocks.lastOrNull()?.id
        uploads += Upload(token, name, at)
        return token
    }

    /** The upload is over: the picture goes in where the stand-in was, or nothing does when it failed. */
    fun finishUpload(token: Long, file: IssueFile?) {
        val upload = uploads.firstOrNull { it.token == token } ?: return
        uploads.remove(upload)
        if (file == null || mediaKind(file) == null) return
        uploaded[file.id] = file
        val line = EditorBlock(BlockKind.Paragraph, fileMarkdown(file))
        val i = indexOf(upload.afterBlockId).let { if (it < 0) doc.blocks.lastIndex else it }
        val at = doc.blocks.getOrNull(i)
        val blocks = if (at != null && at.kind == BlockKind.Paragraph && at.text.isBlank()) {
            doc.blocks.mapIndexed { k, b -> if (k == i) line else b }
        } else {
            doc.blocks.take(i + 1) + line + doc.blocks.drop(i + 1)
        }
        doc = shown(doc.copy(blocks = blocks.mapIndexed { k, b -> if (b === line || k == i + 1) b.copy(gap = null) else b }))
        syncFields()
        commit()
    }

    companion object {
        /** A document with somewhere to type: after a picture, a divider or code there is always an empty line. */
        internal fun shown(doc: EditorDoc): EditorDoc {
            val last = doc.blocks.lastOrNull()
            val needsLine = last == null || last.kind == BlockKind.Rule || last.kind == BlockKind.Code || last.picture() != null
            return if (needsLine) doc.copy(blocks = doc.blocks + EditorBlock(BlockKind.Paragraph, "")) else doc
        }
    }
}
