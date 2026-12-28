package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.shell.LatestView
import java.io.File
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

class LatestViewStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "views.preferences_pb") }

    @After
    fun close() = scopes.forEach { it.cancel() }

    private suspend fun open(): LatestViewStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return LatestViewStore(PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    private val team = ReplicaKey("https://zk.test", "m1", "w1")
    private val home = ReplicaKey("https://zk.test", "m2", "w2")
    private val issue = LatestView("my", "issue/{key}", mapOf("key" to "ZIR-1"))
    private val pulse = LatestView("pulse")

    @Test
    fun `each workspace keeps its own view across restarts`() = runBlocking {
        open().run {
            save(team, issue)
            save(home, pulse)
        }
        assertEquals(mapOf(latestViewKey(team) to issue, latestViewKey(home) to pulse), open().loadAll())
    }

    @Test
    fun `sign-out forgets them all`() = runBlocking {
        open().run {
            save(team, issue)
            clear()
        }
        assertEquals(emptyMap<String, LatestView>(), open().loadAll())
    }
}
