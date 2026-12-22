package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.ui.inbox.ScopePage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ScopeStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "layout_prefs.preferences_pb") }

    @After
    fun close() = scopes.forEach { it.cancel() }

    private suspend fun open(): ScopeStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return ScopeStore(PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    @Test
    fun `each page keeps its own projects across restarts`() = runBlocking {
        val store = open()
        store.save(ScopePage.Decisions, setOf("a", "b"))
        store.save(ScopePage.Mentions, setOf("c"))
        store.save(ScopePage.Mentions, emptySet())

        val reloaded = open().loadAll()
        assertEquals(setOf("a", "b"), reloaded[ScopePage.Decisions])
        assertEquals(emptySet<String>(), reloaded[ScopePage.Mentions])
    }
}
