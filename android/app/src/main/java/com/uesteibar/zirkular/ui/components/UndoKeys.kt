package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.platform.LocalView

enum class UndoKey { Undo, Redo }

/** What Ctrl+Z, Ctrl+Shift+Z and Ctrl+Y ask for, null for any other key. */
val KeyEvent.undoKey: UndoKey?
    get() = when {
        !isCtrlPressed -> null
        key == Key.Y || (key == Key.Z && isShiftPressed) -> UndoKey.Redo
        key == Key.Z -> UndoKey.Undo
        else -> null
    }

/**
 * For every text field that keeps its own undo: hands it Ctrl+Z, Ctrl+Shift+Z and Ctrl+Y past the on-screen
 * keyboard, which answers them from its own memory, with the words of a field typed in before.
 */
@Composable
fun Modifier.undoPastKeyboard(): Modifier {
    val view = LocalView.current
    return onPreInterceptKeyBeforeSoftKeyboard { event ->
        val ours = event.undoKey != null
        if (ours) view.dispatchKeyEvent(event.nativeKeyEvent)
        ours
    }
}
