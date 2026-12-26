package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * Keeps what [content] would save for process death only while [open]. A sheet stays composed after it
 * closed, for its way out; nothing composes it after a restore, so what it saved would be taken by the next
 * opening. `rememberSaveable` inputs do not stop that: a restored value ignores them.
 */
@Composable
fun SavedWhileOpen(open: Boolean, content: @Composable () -> Unit) {
    val registry = LocalSaveableStateRegistry.current
    // Not null while closed: rememberSaveable does not register again after it had no registry.
    val unsaved = remember { SaveableStateRegistry(null) { true } }
    CompositionLocalProvider(LocalSaveableStateRegistry provides if (open) registry ?: unsaved else unsaved, content = content)
}

/** What a sheet's search field keeps: its text, and whether the sheet was up. */
private class SheetQuery(var open: Boolean, query: String) {
    val text = mutableStateOf(query)

    companion object {
        val Saver = listSaver<SheetQuery, Any>({ listOf(it.open, it.text.value) }, { SheetQuery(it[0] as Boolean, it[1] as String) })
    }
}

/**
 * The search text of a sheet. It comes back after the process died with the sheet [open], and the next opening
 * starts empty: the text is emptied then and not on the way out, so the list does not jump while the sheet leaves.
 */
@Composable
fun rememberSheetQuery(open: Boolean): MutableState<String> {
    val kept = rememberSaveable(saver = SheetQuery.Saver) { SheetQuery(open = false, query = "") }
    if (open && !kept.open) kept.text.value = ""
    kept.open = open
    return kept.text
}
