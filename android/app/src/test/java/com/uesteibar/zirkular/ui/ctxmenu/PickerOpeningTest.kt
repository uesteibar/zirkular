package com.uesteibar.zirkular.ui.ctxmenu

import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import com.uesteibar.zirkular.ui.components.NoNodes
import com.uesteibar.zirkular.ui.pickers.Property
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Draws a frame as soon as one is asked for. */
private object AtOnce : MonotonicFrameClock {
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0)
}

/** One process: the list's context menu, the note of the picker it opened, and what Android would keep. */
private class Process(restored: Map<String, List<Any?>>? = null) {
    private val registry = SaveableStateRegistry(restored) { true }
    private val recomposer = Recomposer(Dispatchers.Unconfined + AtOnce)
    private lateinit var state: IssueContextMenuState
    private var note: MutableState<String>? = null
    var issue: String? = null
        private set
    val typed get() = note!!.value
    val pickerProperty get() = state.pickerProperty

    init {
        CoroutineScope(Dispatchers.Unconfined + AtOnce).launch { recomposer.runRecomposeAndApplyChanges() }
        Composition(NoNodes(), recomposer).setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                state = rememberIssueContextMenuState()
                PickerOpening(state) { key ->
                    issue = key
                    note = rememberSaveable { mutableStateOf("") }
                }
            }
        }
    }

    /** A row's menu opens a picker. */
    fun open(key: String) {
        state.openPicker(key, Property.Status)
        Snapshot.sendApplyNotifications()
    }

    fun type(words: String) {
        note!!.value = words
    }

    fun die() = registry.performSave()
}

class PickerOpeningTest {
    @Test
    fun `what was typed comes back with its issue, and no picker opens over it`() {
        val first = Process().apply { open("ACME-1"); type("Acme sign-off") }
        val next = Process(first.die())
        assertEquals("ACME-1", next.issue)
        assertEquals("Acme sign-off", next.typed)
        assertNull(next.pickerProperty)
    }

    @Test
    fun `the next opening starts fresh, on the same issue too`() {
        val first = Process().apply { open("ACME-1"); type("Acme abandoned"); open("ACME-1") }
        assertEquals("", first.typed)
        val next = Process(first.die()).apply { open("ACME-1") }
        assertEquals("", next.typed)
    }

    @Test
    fun `an opening after a restore does not take what the one before the kill saved`() {
        val first = Process().apply { open("ACME-1"); type("Acme kept") }
        val next = Process(first.die()).apply { open("ACME-2") }
        assertEquals("ACME-2", next.issue)
        assertEquals("", next.typed)
    }

    @Test
    fun `nothing comes back when no picker was ever opened`() {
        val next = Process(Process().die())
        assertNull(next.issue)
    }
}
