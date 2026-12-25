package com.uesteibar.zirkular.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long typing pauses before the text is saved; the web's `SAVE_DELAY_MS`. */
const val SAVE_DELAY_MS = 500L

/**
 * Debounced writes for text that is saved while it is typed (the web's `createAutosave`). One write runs at a
 * time and each reads the newest text when its turn comes, so the last text typed is the last one saved.
 * [write] answers whether it went through; when it did not, [onFailure] gets a function that writes again.
 * [onSettled] is told after each write, whatever it answered.
 */
class Autosave<T>(
    private val scope: CoroutineScope,
    private val delayMs: Long = SAVE_DELAY_MS,
    private val write: suspend (T) -> Boolean,
    private val onFailure: (retry: () -> Unit) -> Unit,
    private val onSettled: () -> Unit = {},
) {
    private class Held<T>(val value: T)

    /** What is still to be written. A screen that reads [pending] redraws when it changes. */
    private var latest by mutableStateOf<Held<T>?>(null)
    private var timer: Job? = null
    private val turn = Mutex()

    /** The text not saved yet, or null when the server has all that was typed. */
    val pending: T? get() = latest?.value

    /** Text changed: it is saved once typing pauses. */
    fun change(value: T) {
        latest = Held(value)
        timer?.cancel()
        timer = scope.launch {
            delay(delayMs)
            timer = null
            scope.launch { run() }
        }
    }

    /** Save now, as when the field loses focus or the page is left. */
    fun flush(): Job {
        timer?.cancel()
        timer = null
        return scope.launch { run() }
    }

    /** Takes [value] as still to be written, without writing it yet: text kept from before. */
    fun keep(value: T) {
        latest = Held(value)
    }

    /** Nothing is to be written any more: no later flush or retry writes what was pending. */
    fun drop() {
        timer?.cancel()
        timer = null
        latest = null
    }

    private suspend fun run() {
        turn.withLock {
            val next = latest ?: return@withLock
            if (write(next.value)) {
                // Newer text typed meanwhile is still to be written.
                if (latest === next) latest = null
            } else if (latest != null) {
                onFailure { scope.launch { run() } }
            }
            onSettled()
        }
    }
}
