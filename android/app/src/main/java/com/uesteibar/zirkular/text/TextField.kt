package com.uesteibar.zirkular.text

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.ui.editor.Autosave
import com.uesteibar.zirkular.ui.editor.SAVE_DELAY_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.Serializable

/** What someone else's text is, when it did not go on screen. [by] is their member id, when known. */
@Serializable
data class Theirs(val text: String, val by: String?)

/**
 * What a field still has to remember: the server text it was typed over, the text not saved yet, the text on
 * screen and theirs.
 */
@Serializable
data class Draft(
    val base: String,
    val text: String? = null,
    val screen: String? = null,
    val theirs: Theirs? = null,
    /** The server said this text cannot be saved (the issue is gone, say): nothing sends it on its own again. */
    val refused: Boolean = false,
)

/**
 * The rules of a title or description typed in place: what the field shows, when it writes, and when someone
 * else's text is kept beside it. The web's `editor/textField.ts` is the reference.
 *
 * - With nothing typed and nothing unsaved, the field shows the server.
 * - Text that was typed stays on screen; a change by someone else is then [theirs], not put in the field.
 * - Only text that is still unsaved is ever written.
 *
 * [write] answers whether it went through, and [onChange] is told whenever what [draft] says may have changed.
 * Everything here runs on [scope]'s thread.
 */
class TextField(
    stored: String,
    scope: CoroutineScope,
    write: suspend (String) -> Boolean,
    onFailure: (retry: () -> Unit) -> Unit,
    delayMs: Long = SAVE_DELAY_MS,
    draft: Draft? = null,
    private val onChange: () -> Unit = {},
) {
    var theirs by mutableStateOf(draft?.theirs)
        private set
    var focused by mutableStateOf(false)
        private set

    /** Something was typed since the caret arrived. */
    private var typed by mutableStateOf(false)

    /** The typed text, while it may differ from the server's. */
    private var held by mutableStateOf(draft?.screen)
    private var emptied = false

    /** The server text as last seen. */
    private var server by mutableStateOf(draft?.base ?: stored)

    /**
     * The server text a write under way started from: a failed one goes back to it, which is nobody's edit.
     * It stays until a write succeeds or someone else writes: a failed write may take mine off the screen late.
     */
    private var before: String? = null

    /** Every text typed here. The server showing one of them back is not someone else's edit. */
    private val mine = mutableSetOf<String>()

    private val autosave = Autosave<String>(
        scope,
        delayMs,
        write = { text ->
            before = before ?: server
            write(text).also { if (it) before = null }
        },
        onFailure = onFailure,
        onSettled = onChange,
    )

    init {
        draft?.screen?.let(::remember)
        draft?.text?.let {
            remember(it)
            autosave.keep(it)
        }
    }

    /** The text not saved yet. */
    val unsaved: String? get() = autosave.pending

    /** The caret is there and something was typed: what is on screen is not to be replaced. */
    val typing: Boolean get() = focused && typed

    private val keeps: Boolean get() = unsaved != null || theirs != null

    /** The text the field holds. */
    val shown: String get() = held?.takeIf { focused || keeps } ?: server

    fun focus() {
        if (unsaved == null) {
            held = null
            theirs = null
            mine.clear()
        }
        focused = true
        typed = false
        onChange()
    }

    /** [text] is what is on screen, [save] what that writes: null writes nothing. */
    fun type(text: String, save: String?) {
        typed = true
        held = text
        emptied = save == null
        remember(text)
        if (save == null) {
            autosave.drop()
        } else {
            mine.add(save)
            autosave.change(save)
        }
        onChange()
    }

    fun blur() {
        focused = false
        // A field left empty that saves nothing: what the server has comes back, without a word.
        if (emptied) {
            held = null
            theirs = null
            emptied = false
        }
        onChange()
        flush()
    }

    /** The server's text, as it is now. [by]: who wrote it, when known. */
    fun moved(text: String, by: String? = null) {
        if (text == server) {
            // The history that names the writer may come after the text.
            val other = theirs
            if (by != null && other?.text == text && other.by != by) {
                theirs = Theirs(text, by)
                onChange()
            }
            return
        }
        server = text
        val echo = text in mine || (unsaved != null && text == before)
        if (!echo) {
            before = null
            if (keeps || typing) theirs = Theirs(text, by) else held = null
        }
        onChange()
    }

    /** Their text takes the place of mine, which is never written after this. */
    fun useTheirs() {
        val text = theirs?.text ?: return
        theirs = null
        typed = false
        held = text
        remember(text)
        autosave.drop()
        // Written only when the server does not hold it already: my text may have been saved over it.
        autosave.change(text)
        onChange()
        flush()
    }

    /** Writes what is unsaved now. */
    fun flush(): Job = autosave.flush()

    /** Forgets what is unsaved, for good. */
    fun discard() = autosave.drop()

    /** What must outlive this object, or null when the server has everything and there is nothing to tell. */
    fun draft(): Draft? =
        if (unsaved == null && theirs == null) null else Draft(base = before ?: server, text = unsaved, screen = held, theirs = theirs)

    private fun remember(text: String) {
        mine.add(text)
        // The server trims what it stores, so the text may come back either way.
        mine.add(text.trim())
    }
}
