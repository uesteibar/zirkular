package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.uesteibar.zirkular.ui.editor.Autosave
import com.uesteibar.zirkular.ui.editor.EditorState
import kotlinx.coroutines.CoroutineScope

/**
 * The editor of [key]'s description, saved as it is typed (after a pause, on leaving the field and on leaving
 * the page). [writeScope] outlives the page, so that the last text still goes out. What the server sends is loaded
 * only while nothing here is waiting to be saved and the caret is elsewhere.
 */
@Composable
fun rememberDescriptionEditor(key: String, description: String?, actions: IssueActions, writeScope: CoroutineScope): EditorState =
    rememberDescriptionEditor(key, description, writeScope, write = { actions.writeDescription(key, it) }, onFailure = actions::saveFailed)

/** The same for any description: [write] answers whether it went through, and [onFailure] gets a retry when it did not. */
@Composable
fun rememberDescriptionEditor(
    key: String,
    description: String?,
    writeScope: CoroutineScope,
    write: suspend (String) -> Boolean,
    onFailure: (retry: () -> Unit) -> Unit,
): EditorState {
    val uiScope = rememberCoroutineScope()
    val editor = remember(key) { EditorState(description.orEmpty(), uiScope) }
    val saver = remember(key) {
        Autosave<String>(writeScope, write = write, onFailure = onFailure).also { it.markSaved(description.orEmpty()) }
    }
    SideEffect {
        editor.onChange = { saver.change(it) }
        editor.onBlur = { saver.flush() }
    }
    DisposableEffect(key) { onDispose { saver.flush() } }
    LaunchedEffect(description) {
        if (description != null && !editor.isFocused && !saver.isBusy) {
            editor.load(description)
            saver.markSaved(description)
        }
    }
    return editor
}
