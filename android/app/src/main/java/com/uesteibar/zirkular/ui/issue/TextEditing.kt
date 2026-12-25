package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.uesteibar.zirkular.text.DraftKey
import com.uesteibar.zirkular.text.TextDrafts
import com.uesteibar.zirkular.text.TextField
import com.uesteibar.zirkular.ui.editor.EditorState

private val LINE_BREAKS = Regex("\\r\\n|\\r|\\n")

/** A title is one line of text that wraps: new lines from the keyboard or a paste become spaces. */
fun normalizeTitleInput(raw: String): String = raw.replace(LINE_BREAKS, " ")

/** A title's field as a text input uses it: one line, saved trimmed, and a blank one saves nothing. */
class TitleEditor(private val source: TextField) {
    val text: String get() = source.shown
    val isFocused: Boolean get() = source.focused

    /** The input gained or lost the caret. */
    fun focusChanged(focused: Boolean) {
        if (focused == source.focused) return
        if (focused) source.focus() else source.blur()
    }

    fun type(raw: String) {
        val text = normalizeTitleInput(raw)
        source.type(text, text.trim().ifEmpty { null })
    }
}

/**
 * The field of [key] while a page shows it. [stored] is the text the replica holds (null while it has none) and
 * [by] who else wrote it last. It is saved as it is typed, after a pause, on leaving the field and on leaving the
 * page; [onFailure] says that a write failed and gets a retry.
 */
@Composable
fun rememberTextField(
    drafts: TextDrafts,
    key: DraftKey,
    stored: String?,
    by: String?,
    onFailure: (field: String, retry: () -> Unit) -> Unit,
): TextField {
    val held = remember(drafts, key) { drafts.open(key, stored.orEmpty()) }
    val failure by rememberUpdatedState(onFailure)
    DisposableEffect(held) {
        drafts.attach(held) { failure(key.toString(), it) }
        onDispose {
            // A page that goes may never hear that the caret left.
            if (held.field.focused) held.field.blur()
            drafts.detach(held)
        }
    }
    LaunchedEffect(held, stored, by) { if (stored != null) held.field.moved(stored, by) }
    return held.field
}

/** The Markdown editor of a description's [field]. */
@Composable
fun rememberDescriptionEditor(field: TextField): EditorState {
    val uiScope = rememberCoroutineScope()
    val editor = remember(field) { EditorState(field.shown, uiScope) }
    SideEffect { editor.onChange = { field.type(it, it) } }
    LaunchedEffect(editor) {
        var focused = false
        // Read between frames: the caret moving from one block to the next is not the field losing it.
        snapshotFlow { editor.isFocused }.collect {
            if (it != focused) {
                focused = it
                if (it) field.focus() else field.blur()
            }
        }
    }
    val shown = field.shown
    val typing = field.typing
    LaunchedEffect(editor, shown, typing) { if (!typing) editor.load(shown) }
    return editor
}
