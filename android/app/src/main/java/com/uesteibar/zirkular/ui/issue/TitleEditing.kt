package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.ui.editor.Autosave
import kotlinx.coroutines.CoroutineScope

private val LINE_BREAKS = Regex("\\r\\n|\\r|\\n")

/** A title is one line of text that wraps: new lines from the keyboard or a paste become spaces. */
fun normalizeTitleInput(raw: String): String = raw.replace(LINE_BREAKS, " ")

/** What the autosave saves for [raw]: one line and trimmed. A blank title saves nothing new, so [lastSaved] stays. */
fun titleToSave(raw: String, lastSaved: String): String = normalizeTitleInput(raw).trim().ifEmpty { lastSaved }

/** The text the field shows after it loses focus: a blank title gives way to the last saved one, without a word. */
fun titleAfterBlur(shown: String, lastSaved: String): String = if (shown.isBlank()) lastSaved else shown

/**
 * The issue's title as it is edited in place: the text on screen, whether the field has the caret and the
 * callbacks that save it. A title that came from the server never replaces a draft while the field is focused.
 */
class TitleEditor(initial: String) {
    var text by mutableStateOf(initial)
        private set
    var isFocused by mutableStateOf(false)
        private set
    private var saved = initial

    var onChange: (String) -> Unit = {}
    var onBlur: () -> Unit = {}

    /** A title came from the server: remember it; it is shown only while [show] says the field can take it. */
    fun serverTitle(title: String, show: Boolean) {
        saved = title
        if (show) text = title
    }

    /** The field gained or lost the caret. Leaving a blank title puts the last saved one back. */
    fun focusChanged(focused: Boolean) {
        if (focused == isFocused) return
        isFocused = focused
        if (!focused) {
            text = titleAfterBlur(text, saved)
            onBlur()
        }
    }

    /** The field changed: new lines become spaces and what is blank never replaces the saved title. */
    fun type(raw: String) {
        text = normalizeTitleInput(raw)
        onChange(titleToSave(text, saved))
    }
}

/**
 * The editor of [key]'s title, saved as it is typed (after a pause, on leaving the field and on leaving the page).
 * [writeScope] outlives the page, so that the last text still goes out. What the server sends is loaded only while
 * nothing here is waiting to be saved and the caret is elsewhere.
 */
@Composable
fun rememberTitleEditor(key: String, title: String?, actions: IssueActions, writeScope: CoroutineScope): TitleEditor =
    rememberTitleEditor(key, title, writeScope, write = { actions.writeTitle(key, it) }, onFailure = actions::saveFailed)

/** The same for any title: [write] answers whether it went through, and [onFailure] gets a retry when it did not. */
@Composable
fun rememberTitleEditor(
    key: String,
    title: String?,
    writeScope: CoroutineScope,
    write: suspend (String) -> Boolean,
    onFailure: (retry: () -> Unit) -> Unit,
): TitleEditor {
    val editor = remember(key) { TitleEditor(title.orEmpty()) }
    val saver = remember(key) {
        Autosave<String>(writeScope, write = write, onFailure = onFailure).also { it.markSaved(title.orEmpty()) }
    }
    SideEffect {
        editor.onChange = { saver.change(it) }
        editor.onBlur = { saver.flush() }
    }
    DisposableEffect(key) { onDispose { saver.flush() } }
    LaunchedEffect(title) {
        if (title != null) {
            val show = !editor.isFocused && !saver.isBusy
            editor.serverTitle(title, show)
            if (show) saver.markSaved(title)
        }
    }
    return editor
}
