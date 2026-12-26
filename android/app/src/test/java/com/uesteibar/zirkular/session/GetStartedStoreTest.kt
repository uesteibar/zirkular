package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GetStartedStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "layout_prefs.preferences_pb") }

    @After
    fun close() = scopes.forEach { it.cancel() }

    private suspend fun open(): GetStartedStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return GetStartedStore(PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    @Test
    fun `the mark of each person in each workspace survives a restart`() = runBlocking {
        val home = ReplicaKey("https://z.example", "u1", "w1")
        val work = ReplicaKey("https://z.example", "u1", "w2")
        val other = ReplicaKey("https://z.example", "u2", "w1")
        val store = open()
        store.save(home, GetStartedMark.Hidden)
        store.save(work, GetStartedMark.Finished)

        val marks = open().loadAll()
        assertEquals(GetStartedMark.Hidden, marks[getStartedKey(home)])
        assertEquals(GetStartedMark.Finished, marks[getStartedKey(work)])
        assertNull(marks[getStartedKey(other)])
    }
}
