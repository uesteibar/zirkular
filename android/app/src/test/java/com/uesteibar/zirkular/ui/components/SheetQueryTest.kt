package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

/** One process: a sheet with a search field, and what Android would keep of it. */
private class Searching(restored: Map<String, List<Any?>>? = null) {
    private val registry = SaveableStateRegistry(restored) { true }
    private val composition = Composition(NoNodes(), Recomposer(Dispatchers.Unconfined))
    private var field: MutableState<String>? = null
    val text get() = field!!.value

    fun sheet(open: Boolean) = composition.setContent {
        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
            field = rememberSheetQuery(open)
        }
    }

    fun type(words: String) {
        field!!.value = words
    }

    fun die() = registry.performSave()
}

class SheetQueryTest {
    @Test
    fun `a search comes back with its open sheet`() {
        val first = Searching().apply { sheet(open = true); type("Acme depot") }
        val next = Searching(first.die()).apply { sheet(open = true) }
        assertEquals("Acme depot", next.text)
    }

    @Test
    fun `a sheet closed before the process died opens empty`() {
        val first = Searching().apply { sheet(open = true); type("Acme abandoned"); sheet(open = false) }
        val next = Searching(first.die()).apply { sheet(open = false); sheet(open = true) }
        assertEquals("", next.text)
    }

    @Test
    fun `the next opening starts empty`() {
        val sheet = Searching().apply { sheet(open = true); type("Acme first"); sheet(open = false); sheet(open = true) }
        assertEquals("", sheet.text)
    }

    @Test
    fun `the list keeps its search while the sheet leaves`() {
        val sheet = Searching().apply { sheet(open = true); type("Acme leaving"); sheet(open = false) }
        assertEquals("Acme leaving", sheet.text)
    }
}
