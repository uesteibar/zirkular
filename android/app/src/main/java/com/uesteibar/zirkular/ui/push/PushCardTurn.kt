package com.uesteibar.zirkular.ui.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * When the "get notified" card shows: once on this phone, and never in a build that cannot push. After pairing, or for
 * a person with the first steps when they sent the line to their agent or closed that page.
 */
class PushCardTurn(
    private val canPush: Boolean,
    private val wasShown: suspend () -> Boolean,
    private val markShown: suspend () -> Unit,
    private val scope: CoroutineScope,
) {
    private val open = MutableStateFlow(false)
    val isOpen: StateFlow<Boolean> = open.asStateFlow()

    private val waits = MutableStateFlow(false)

    /** Somebody has just paired, and nobody knows yet if the first steps are for them. */
    val waitsForWho: StateFlow<Boolean> = waits.asStateFlow()

    fun paired() {
        waits.value = canPush
    }

    fun known(inSteps: Boolean) {
        if (waits.compareAndSet(expect = true, update = false) && !inSteps) offer()
    }

    fun offer() {
        if (canPush) scope.launch { if (!wasShown()) open.value = true }
    }

    fun close() {
        open.value = false
        scope.launch { markShown() }
    }
}
