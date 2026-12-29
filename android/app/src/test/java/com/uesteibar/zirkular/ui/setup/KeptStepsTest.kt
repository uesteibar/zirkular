package com.uesteibar.zirkular.ui.setup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.replica.ReplicaKey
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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeptStepsTest {
    @get:Rule val folder = TemporaryFolder()

    private val writer = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var disk: CoroutineScope? = null
    private val file by lazy { File(folder.root, "layout_prefs.preferences_pb") }
    private val home = ReplicaKey("https://z.example", "u1", "w1")

    @After
    fun close() = listOfNotNull(writer, disk).forEach { it.cancel() }

    /** The app started again: a new process, over what is on the phone. */
    private suspend fun start(): KeptSteps {
        writer.coroutineContext.job.children.forEach { it.join() }
        disk?.coroutineContext?.job?.cancelAndJoin()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { disk = it }
        return KeptSteps(PreferenceDataStoreFactory.create(scope = scope) { file }, writer)
    }

    private suspend fun open() = start().apply { load() }

    private fun KeptSteps.at(key: ReplicaKey) = state.value?.get(setUpKey(key))

    @Test
    fun `the way, the code and when it was shared survive a restart`() = runBlocking {
        val kept = Kept(way = Way.Self, code = "BTQ-YNM", until = 9_000, sharedAt = 4_000)
        open().keep(home) { kept }
        assertEquals(kept, open().at(home))
    }

    @Test
    fun `each person has their own in each workspace of each server`() = runBlocking {
        open().keep(home) { copy(way = Way.Agent) }
        val again = open()
        for (other in listOf(home.copy(memberId = "u2"), home.copy(workspaceId = "w2"), home.copy(server = "https://y.example"))) assertNull(again.at(other))
    }

    @Test
    fun `a change keeps the rest`() = runBlocking {
        val steps = open()
        steps.keep(home) { copy(way = Way.Self) }
        steps.keep(home) { copy(code = "BTQ-YNM", until = 9_000) }
        assertEquals(Kept(way = Way.Self, code = "BTQ-YNM", until = 9_000), steps.at(home))
    }

    @Test
    fun `steps that are over keep nothing else`() = runBlocking {
        val steps = open()
        steps.keep(home) { copy(way = Way.Self, code = "BTQ-YNM", until = 9_000) }
        steps.end(home)
        assertEquals(Kept(over = true), open().at(home))
    }

    @Test
    fun `sign-out forgets every code, and not the way`() = runBlocking {
        val work = home.copy(workspaceId = "w2")
        open().run {
            keep(home) { Kept(way = Way.Self, code = "BTQ-YNM", until = 9_000, sharedAt = 4_000) }
            keep(work) { Kept(code = "KXR-4DP", until = 9_000) }
        }
        // Signed out as the app starts, before anything was read.
        start().forgetCodes()

        val after = open()
        assertEquals(Kept(way = Way.Self), after.at(home))
        assertEquals(Kept(), after.at(work))
    }
}
