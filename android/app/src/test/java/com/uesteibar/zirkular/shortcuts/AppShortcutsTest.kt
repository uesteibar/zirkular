package com.uesteibar.zirkular.shortcuts

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.session.StoredSession
import org.junit.Assert.assertEquals
import org.junit.Test

class AppShortcutsTest {
    private fun workspaces(vararg slugs: String) = slugs.map { Workspace(id = "w_$it", slug = it, name = it.uppercase()) }

    private fun session(workspaces: List<Workspace>, vararg recent: String) = StoredSession(
        server = "http://zk.example",
        token = "t",
        member = Member(id = "m_1", kind = "human", name = "Ana", short = "ana", avatar = "AR"),
        workspaces = workspaces,
        recent = recent.map { "w_$it" },
    )

    @Test
    fun `the open workspace comes first, then the others by last use, then a new issue in the open one`() {
        val shortcuts = appShortcuts(session(workspaces("home", "club", "work"), "work", "home"))

        assertEquals(
            listOf(
                "zirkular://w/work",
                "zirkular://w/home",
                "zirkular://w/club",
                "zirkular://w/work/compose",
            ),
            shortcuts.map { it.link.text },
        )
        assertEquals(listOf("WORK", "HOME", "CLUB", "New issue"), shortcuts.map { it.label })
    }

    @Test
    fun `three workspaces at most, those last used, so that a new issue always has its row`() {
        val shortcuts = appShortcuts(session(workspaces("a", "b", "c", "d", "e"), "e", "d", "c"))

        assertEquals(listOf("E", "D", "C", "New issue"), shortcuts.map { it.label })
    }

    @Test
    fun `a workspace keeps its shortcut when its slug and name change, and its grey wherever it is listed`() {
        val before = session(workspaces("home", "work"), "home", "work")
        val renamed = before.copy(
            workspaces = before.workspaces.map { if (it.slug == "work") it.copy(slug = "job", name = "Job") else it },
            recent = before.recent.reversed(),
        )

        val was = appShortcuts(before).single { it.label == "WORK" }
        val isNow = appShortcuts(renamed).single { it.label == "Job" }

        assertEquals(was.id, isNow.id)
        assertEquals(was.icon, (isNow.icon as ShortcutIcon.Chip).copy(initial = "W"))
    }

    @Test
    fun `a workspace with a picture has it on its shortcut in place of its letter`() {
        val pictured = workspaces("home", "work").map { if (it.slug == "work") it.copy(avatarImage = "data:image/png;base64,AAAA") else it }

        val icons = appShortcuts(session(pictured, "work")).map { (it.icon as? ShortcutIcon.Chip)?.picture }

        assertEquals(listOf("data:image/png;base64,AAAA", null, null), icons)
    }

    @Test
    fun `nobody signed in, or no workspace known yet, has none`() {
        assertEquals(emptyList<AppShortcut>(), appShortcuts(null))
        assertEquals(emptyList<AppShortcut>(), appShortcuts(session(emptyList())))
    }
}
