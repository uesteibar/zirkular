package com.uesteibar.zirkular.ui.editor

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
 */
class Autosave<T>(
    private val scope: CoroutineScope,
    private val delayMs: Long = SAVE_DELAY_MS,
    private val write: suspend (T) -> Boolean,
    private val onFailure: (retry: () -> Unit) -> Unit,
) {
    private class Held<T>(val value: T)

    private var latest: Held<T>? = null
    private var saved: Held<T>? = null
    private var timer: Job? = null
    private val turn = Mutex()

    /** Text is waiting for its pause, or being written: what comes from the server now is not newer than the text here. */
    val isBusy: Boolean get() = timer != null || turn.isLocked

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

    /** The text the saved copy is known to hold: what a reload brings is not a change to write. */
    fun markSaved(value: T) {
        saved = Held(value)
    }

    private suspend fun run() {
        turn.withLock {
            val next = latest
            if (next != null && saved?.value != next.value) {
                if (write(next.value)) saved = next else onFailure { scope.launch { run() } }
            }
        }
    }
}
