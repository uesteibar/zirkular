package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.ui.lists.ALL_SCOPE
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.lists.MY_SCOPE
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import com.uesteibar.zirkular.ui.workspaces.WorkspaceIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LayoutStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "layout_prefs.preferences_pb") }

    @After
    fun close() = scopes.forEach { it.cancel() }

    private suspend fun open(): LayoutStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return LayoutStore(PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    @Test
    fun `page layout keys isolate My issues, All projects, and each project id`() {
        val kMy = layoutPrefKey(MY_SCOPE)
        val kAll = layoutPrefKey(ALL_SCOPE)
        val kP1 = layoutPrefKey("proj-1")
        val kP2 = layoutPrefKey("proj-2")
        assertEquals("layout:my", kMy)
        assertEquals("layout:all", kAll)
        assertEquals("layout:project:proj-1", kP1)
        assertNotEquals(kP1, kP2)
        // A project literally named "my" or "all" wouldn't collide with scopes, and epic tabs share project id.
        assertEquals(kP1, layoutPrefKey("proj-1"))
    }

    @Test
    fun `saved layouts persist per page across restarts and default to List`() = runBlocking {
        val store = open()
        store.save(MY_SCOPE, ProjectLayout.Daily)
        store.save("proj-1", ProjectLayout.Board)
        store.save(ALL_SCOPE, ProjectLayout.Daily)

        val reloaded = open().loadAll()
        val ui = ListsUiState(initialLayouts = reloaded)
        assertEquals(ProjectLayout.Daily, ui.layoutFor(MY_SCOPE))
        assertEquals(ProjectLayout.Board, ui.layoutFor("proj-1"))
        assertEquals(ProjectLayout.Daily, ui.layoutFor(ALL_SCOPE))
        assertEquals(ProjectLayout.List, ui.layoutFor("proj-unsaved"))
    }

    @Test
    fun `My issues never accepts Board and unknown values fall back to List`() = runBlocking {
        assertEquals(ProjectLayout.List, decodeLayoutForPage("board", MY_SCOPE))
        assertEquals(ProjectLayout.List, decodeLayoutForPage("unknown-future", "proj-1"))
        assertEquals(ProjectLayout.List, decodeLayoutForPage(null, ALL_SCOPE))

        val store = open()
        store.save(MY_SCOPE, ProjectLayout.Board)
        val ui = ListsUiState(initialLayouts = open().loadAll())
        assertEquals(ProjectLayout.List, ui.layoutFor(MY_SCOPE))
    }

    @Test
    fun `show sub-issues setting is on by default and survives a restart`() = runBlocking {
        val store = open()
        assertTrue("default is on", store.loadShowSubIssues())
        store.saveShowSubIssues(false)
        assertFalse(open().loadShowSubIssues())
        open().saveShowSubIssues(true)
        assertTrue(open().loadShowSubIssues())
    }

    @Test
    fun `the workspace indicator is the count until the other version is picked, across restarts`() = runBlocking {
        assertEquals(WorkspaceIndicator.Count, open().loadWorkspaceIndicator())
        open().saveWorkspaceIndicator(WorkspaceIndicator.Line)
        assertEquals(WorkspaceIndicator.Line, open().loadWorkspaceIndicator())
    }

    @Test
    fun `show sub-issues setting stays out of saved layouts and hydrates the list state`() = runBlocking {
        val store = open()
        store.save(MY_SCOPE, ProjectLayout.Daily)
        store.saveShowSubIssues(false)
        val reloaded = open()
        assertEquals(mapOf(layoutPrefKey(MY_SCOPE) to ProjectLayout.Daily), reloaded.loadAll())
        val ui = ListsUiState(
            initialLayouts = reloaded.loadAll(),
            initialShowSubIssues = reloaded.loadShowSubIssues(),
        )
        assertEquals(ProjectLayout.Daily, ui.layoutFor(MY_SCOPE))
        assertFalse(ui.showSubIssues)
    }
}
