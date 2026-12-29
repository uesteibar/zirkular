@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.UndoState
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

/** What a cell draws for [LEAD]: a line may break after [LEAD], which would leave an empty line above a long link. */
internal const val CELL_LEAD = "\u2060"

/** What the caret is typing right now: the `@` or `/` word, and the block it is in. */
data class ActiveTrigger(val blockId: Long, val trigger: Trigger, val caret: Int)

/** Where the caret goes once the block with [blockId] is on screen. [nonce] makes every request new. */
data class FocusRequest(val blockId: Long, val caret: Int, val nonce: Long)

/** A snapshot of the focused block and caret offset so a picker can return focus to the same spot. */
data class SavedCaret(val blockId: Long, val caret: Int)

/** A picture on its way up: shown where it will land, and never part of the Markdown. */
data class Upload(val token: Long, val name: String, val afterBlockId: Long?)

/** The last table that was pasted, for undo and redo: a paste makes blocks, which no field's own undo takes back. */
private class Paste(val before: Edit, val after: Edit, var undone: Boolean = false)

/**
 * The text being edited: the blocks, the field of each, who has the caret and what is being typed.
 * [onChange] gets the Markdown whenever the writer changed it (never when it was only loaded).
 * Without [mentions], an `@` is only a letter.
 */
class EditorState(initial: String, private val scope: CoroutineScope, val mentions: Boolean = true) {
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
    private var paste: Paste? = null
    private var lastMarkdown = doc.toMarkdown()

    val isFocused: Boolean get() = focusedId != null
    val isUploading: Boolean get() = uploads.isNotEmpty()
    val markdown: String get() = doc.toMarkdown()

    /** [markdown] for a text that is sent for good, without the empty list item the caret may be on. */
    val sentMarkdown: String get() = doc.withoutEmptyEnd().toMarkdown()
    val isEmpty: Boolean get() = doc.blocks.all { it.isBlankParagraph || (it.kind == BlockKind.Paragraph && it.text.isBlank()) }

    fun field(block: EditorBlock): TextFieldState =
        fields.getOrPut(block.id) { TextFieldState(LEAD + block.text, TextRange(LEAD.length + block.text.length)) }

    private fun indexOf(id: Long?): Int = doc.blocks.indexOfFirst { it.id == id }

    /** The table's cell that has the caret, if one has. */
    private val focusedCell: CellAt? get() = focusedId?.let(doc::cellAt)

    /**
     * [focusedCell], with what its field holds in the document. A cell's field leaves the screen with the caret, and
     * letters typed in the same moment would go with it before the screen reports them.
     */
    private fun heardCell(): CellAt? {
        if (isInTable) focusedId?.let(::fieldChanged)
        return focusedCell
    }

    /** Whether the caret is in a table's cell. */
    val isInTable: Boolean get() = focusedCell != null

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
        val inCell = focusedCell
        val old = inCell?.block ?: indexOf(had)
        val typed = !isEmpty
        val caret = had?.let(::caretOf)
        val parsed = shown(EditorDoc.parse(markdown))
        // How far each block of the old text is from its place in the new one.
        val moved = when {
            fromEnd -> parsed.blocks.size - doc.blocks.size
            inCell != null -> parsed.sameTableAs(doc, inCell.block) - inCell.block
            else -> 0
        }
        val next = parsed.withTableIdsOf(doc, moved)
        val at = when {
            !fromEnd -> old + moved
            typed -> (old + moved).coerceAtLeast(0)
            else -> next.blocks.lastIndex
        }
        val landed = next.blocks.getOrNull(at)
        val rows = landed?.table?.rows
        val keep = when {
            had == null || old < 0 -> null
            inCell != null && rows != null -> rows[minOf(inCell.row, rows.lastIndex)].cells.let { it[minOf(inCell.column, it.lastIndex)] }
            else -> landed?.takeIf { it.typeable } ?: next.blocks.last()
        }
        // The block or cell that takes the caret keeps the old one's id, and with it its field on screen.
        doc = if (keep == null) next else next.withId(keep.id, had!!)
        syncFields()
        trigger = null
        if (keep == null) return
        val to = if (fromEnd && typed) caret!!.coerceAtMost(keep.text.length) else keep.text.length
        focusRequest = FocusRequest(had!!, to, ++nonce)
    }

    fun focusChanged(id: Long, focused: Boolean) {
        if (focused) {
            focusedId = id
            return
        }
        if (focusedId == id) {
            heardCell()
            focusedId = null
            trigger = null
            onBlur()
        }
    }

    /** The field of [id] changed, in text or in selection. */
    fun fieldChanged(id: Long) {
        val text = raw(id) ?: return
        val was = doc.typed(id) ?: return
        val caret = caretOf(id)
        if (text != was.text) {
            doc = doc.withText(id, text)
            val i = indexOf(id)
            val typed = if (i >= 0) EditorOps.shortcut(doc, i, caret) else null
            if (typed != null) {
                apply(typed)
                return
            }
            commit()
        }
        val state = fields[id] ?: return
        trigger = if (focusedId == id && state.selection.collapsed) {
            triggerIn(was.withText(text), caret)?.takeIf { mentions || it.kind != TriggerKind.Mention }?.let { ActiveTrigger(id, it, caret) }
        } else {
            null
        }
    }

    fun requestEnter(id: Long, caret: Int) {
        scope.launch {
            heardCell()
            val cell = doc.cellAt(id)
            val i = indexOf(id)
            if (cell != null) TableOps.below(doc, cell)?.let { apply(it) }
            if (i >= 0) {
                val edit = EditorOps.enter(doc, i, caret)
                // A new line in a block of code is typing in that one field.
                val line = doc.blocks[i].kind == BlockKind.Code && edit.doc.blocks.size == doc.blocks.size
                apply(edit, typed = if (line) id to TextRange(edit.caret) else null)
            }
        }
    }

    fun requestBackspace(id: Long) {
        scope.launch {
            val cell = doc.cellAt(id)
            val i = indexOf(id)
            if (cell != null) TableOps.backspaceAtStart(doc, cell)?.let { apply(it) }
            if (i >= 0) EditorOps.backspaceAtStart(doc, i)?.let { apply(it) }
        }
    }

    /**
     * [text] is pasted over [at] of block [id], which says [said]. False when it is no table here: then it is typed as
     * any other text.
     */
    internal fun requestPaste(id: Long, said: String, at: TextRange, text: String): Boolean {
        val i = indexOf(id)
        if (i < 0) return false
        val before = doc.withText(id, said)
        val edit = EditorOps.paste(before, i, at.min, at.max, text) ?: return false
        scope.launch {
            apply(edit)
            paste = Paste(Edit(before, i, at.max), edit)
        }
        return true
    }

    /** Takes the pasted table out again, if the paste is the last thing that was done to the text. */
    fun undoPaste(): Boolean = paste?.takeUnless { it.undone }?.let { swap(it, it.after, it.before) } ?: false

    /** Puts back what [undoPaste] took out, if nothing was done to the text since. */
    fun redoPaste(): Boolean = paste?.takeIf { it.undone }?.let { swap(it, it.before, it.after) } ?: false

    /** Ctrl+Z: the pasted table first, else what was done in the field with the caret. */
    fun undo() {
        if (!undoPaste()) inField { it.undo() }
    }

    /** Ctrl+Shift+Z and Ctrl+Y. Undone typing comes back before an undone paste: it was undone after it. */
    fun redo() {
        val typing = fields[focusedId]?.undoState?.canRedo == true
        if (typing || !redoPaste()) inField { it.redo() }
    }

    private fun inField(change: (UndoState) -> Unit) {
        val id = focusedId ?: return
        change(fields[id]?.undoState ?: return)
        fieldChanged(id)
    }

    private fun swap(of: Paste, from: Edit, to: Edit): Boolean {
        focusedId?.let(::fieldChanged)
        if (doc.afresh() != from.doc.afresh()) return false
        apply(to)
        of.undone = !of.undone
        return true
    }

    /** The caret goes to the next cell; from the last one, into a new row. */
    fun nextCell() = fromCell(TableOps::next)

    fun previousCell() = fromCell(TableOps::previous)

    /** The caret goes to the text after the table. */
    fun leaveTable() = fromCell(TableOps::leave)

    private fun fromCell(edit: (EditorDoc, CellAt) -> Edit?) {
        val at = heardCell() ?: return
        edit(doc, at)?.let { apply(it) }
    }

    /** Whether [action] can be done where the caret is: never outside a table. */
    fun can(action: TableAction): Boolean = focusedCell?.let { TableOps.can(doc, it, action) } ?: false

    /** Does [action] where the caret is. When that took text away, returns what puts it back. */
    fun act(action: TableAction): (() -> Unit)? {
        val at = heardCell() ?: return null
        val edit = TableOps.act(doc, at, action) ?: return null
        val table = doc.blocks[at.block]
        val cut = TableCut(action, table.table!!, edit.doc.blocks[at.block].table!!, at)
        apply(edit)
        return if (cut.tookText) ({ undo(table.id, cut) }) else null
    }

    private fun undo(table: Long, cut: TableCut) {
        heardCell()
        val i = indexOf(table)
        if (i < 0) return
        val writing = isFocused
        apply(TableOps.undo(doc, i, cut))
        // Nobody asked for the keyboard back.
        if (!writing) focusRequest = null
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
        val block = doc.typed(active.blockId) ?: return
        val (text, caret) = EditorOps.mention(block.text, active.caret, active.trigger, token)
        setText(block, text, caret)
    }

    /** Types an `@` where the caret is, which opens the finder. */
    fun typeAt() {
        val id = focusedId ?: return
        val block = doc.typed(id)?.takeIf { it.kind != BlockKind.Code } ?: return
        val text = block.text
        val at = caretOf(id)
        val spaced = at > 0 && !text[at - 1].isWhitespace()
        val insert = if (spaced) " @" else "@"
        setText(block, text.substring(0, at) + insert + text.substring(at), at + insert.length)
    }

    /** Bold, italic or code around the selection of the focused block. */
    fun mark(marker: String) {
        val id = focusedId ?: return
        val state = fields[id] ?: return
        val block = doc.typed(id)?.takeIf { it.kind != BlockKind.Code } ?: return
        val (next, from, to) = EditorOps.toggleMarker(
            block.text,
            state.selection.start - LEAD.length,
            state.selection.end - LEAD.length,
            marker,
        )
        setText(block, next, from, to)
    }

    private fun setText(b: EditorBlock, text: String, caret: Int, caretEnd: Int = caret) {
        doc = doc.withText(b.id, text)
        syncFields(typed = b.id to TextRange(caret, caretEnd))
        fields[b.id]?.edit { selection = TextRange(LEAD.length + caret, LEAD.length + caretEnd) }
        focusRequest = FocusRequest(b.id, caret, ++nonce)
        commit()
    }

    private fun apply(edit: Edit, typed: Pair<Long, TextRange>? = null) {
        doc = shown(edit.doc)
        syncFields(typed)
        val target = doc.blocks[edit.focus.coerceIn(0, doc.blocks.lastIndex)]
        focusRequest = FocusRequest(edit.cell ?: target.id, edit.caret, ++nonce)
        trigger = null
        commit()
    }

    /** Puts the caret at [caret] in the raw text of a cell that is not a field yet. */
    fun placeCaret(id: Long, caret: Int) {
        focusRequest = FocusRequest(id, caret, ++nonce)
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
        if (doc.typed(saved.blockId) != null) {
            focusRequest = FocusRequest(saved.blockId, saved.caret, ++nonce)
        } else {
            focusEnd()
        }
    }

    fun clearFocusRequest(request: FocusRequest) {
        if (focusRequest == request) focusRequest = null
    }

    /**
     * The fields hold what the blocks hold; fields of blocks that are gone are dropped. A field the document rewrote
     * forgets what was done in it, or undoing that would bring back words which may be in another block by now.
     * [typed] names the field whose new text is its own typing, and where that leaves its caret: that can be undone.
     */
    private fun syncFields(typed: Pair<Long, TextRange>? = null) {
        val all = doc.blocks.flatMap { b -> b.table?.cells ?: listOf(b) }
        fields.keys.retainAll(all.map { it.id }.toSet())
        all.forEach { b ->
            val state = fields[b.id] ?: return@forEach
            if (state.text.toString().removePrefix(LEAD) != b.text) {
                val own = typed?.takeIf { it.first == b.id }?.second
                state.edit {
                    replace(0, length, LEAD + b.text)
                    // Redo puts the caret where this edit leaves it.
                    selection = own?.let { TextRange(LEAD.length + it.start, LEAD.length + it.end) }
                        ?: TextRange(LEAD.length + b.text.length)
                }
                if (own == null) state.undoState.clearHistory()
            }
        }
    }

    private fun commit() {
        val now = doc.toMarkdown()
        if (now == lastMarkdown) return
        lastMarkdown = now
        onChange(now)
    }

    /** A picture is being uploaded: a stand-in shows after the block [after], or the one that has the caret. */
    fun beginUpload(name: String, after: Long? = null): Long {
        val token = ++tokens
        // A cell holds no picture block: it goes under the table.
        val at = after ?: focusedCell?.let { doc.blocks[it.block].id } ?: focusedId ?: doc.blocks.lastOrNull()?.id
        uploads += Upload(token, name, at)
        return token
    }

    /**
     * The upload is over: the picture goes in where the stand-in was, or nothing does when it failed. Returns the block
     * it is in.
     */
    fun finishUpload(token: Long, file: IssueFile?): Long? {
        val upload = uploads.firstOrNull { it.token == token } ?: return null
        uploads.remove(upload)
        if (file == null || mediaKind(file) == null) return null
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
        return line.id
    }

    companion object {
        /** A document with somewhere to type: after a picture, a divider, code or a table there is always an empty line. */
        internal fun shown(doc: EditorDoc): EditorDoc {
            val last = doc.blocks.lastOrNull()
            val needsLine = last == null || last.kind == BlockKind.Code || !last.typeable
            return if (needsLine) doc.copy(blocks = doc.blocks + EditorBlock(BlockKind.Paragraph, "")) else doc
        }
    }
}
