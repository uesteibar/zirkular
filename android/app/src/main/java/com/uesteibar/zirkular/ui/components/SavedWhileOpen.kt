package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry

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
