package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.api.InboxNotice
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.replica.Project
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as `web/src/views/scope/scope.test.ts`. */
class ProjectScopeTest {
    private fun project(id: String, name: String) = Project(id = id, key = id, name = name, nextNumber = 1, createdAt = 0)

    private val projects = mapOf("a" to project("a", "Apple"), "b" to project("b", "Berry"), "c" to project("c", "Cherry"))

    private data class Item(val id: String, val project: String?)

    private val items = listOf(Item("1", "a"), Item("2", "b"), Item("3", "c"), Item("4", "b"))

    private fun narrowed(stored: List<String>, list: List<Item> = items) =
        narrow(list, { it.project }, knownPicks(stored, projects))

    @Test
    fun `shows everything when none is picked`() {
        val r = narrowed(emptyList())
        assertEquals(listOf("1", "2", "3", "4"), r.shown.map { it.id })
        assertEquals(0, r.hidden)
    }

    @Test
    fun `shows the picked projects, several at once, and counts the rest`() {
        val r = narrowed(listOf("a", "c"))
        assertEquals(listOf("1", "3"), r.shown.map { it.id })
        assertEquals(2, r.hidden)
    }

    @Test
    fun `ignores stored ids that are not in the data`() {
        assertEquals(listOf("1"), narrowed(listOf("gone", "a")).shown.map { it.id })
        assertEquals(0, narrowed(listOf("gone")).hidden)
    }

    @Test
    fun `does not hide an item whose project is not known yet`() {
        val r = narrowed(listOf("a"), items + Item("5", null))
        assertEquals(listOf("1", "5"), r.shown.map { it.id })
        assertEquals(3, r.hidden)
    }

    @Test
    fun `turns one project on and off and keeps ids it does not know`() {
        assertEquals(setOf("gone", "a"), toggled(setOf("gone"), "a"))
        assertEquals(setOf("gone"), toggled(setOf("gone", "a"), "a"))
    }

    @Test
    fun `clears the known picks only`() {
        assertEquals(setOf("gone"), cleared(setOf("gone", "a", "b"), projects))
    }

    @Test
    fun `names the control after what is picked`() {
        assertEquals("All projects", scopeName(emptySet(), projects))
        assertEquals("Berry", scopeName(setOf("b"), projects))
        assertEquals("2 projects", scopeName(setOf("b", "a"), projects))
    }

    @Test
    fun `offers every project, those with something waiting first, each group in the order given`() {
        val offered = offeredProjects(listOf("a", "d", "c", "b"), items.drop(1), { it.project })
        assertEquals(listOf(OfferedProject("c", 1), OfferedProject("b", 2), OfferedProject("a", 0), OfferedProject("d", 0)), offered)
    }

    @Test
    fun `keeps the rows of an open list where they are, with their new counts`() {
        val before = offeredProjects(listOf("a", "b", "c"), items.subList(1, 2), { it.project })
        val now = offeredProjects(listOf("a", "b", "d"), items.subList(0, 1), { it.project })
        assertEquals(listOf(OfferedProject("b", 0), OfferedProject("a", 1), OfferedProject("d", 0)), heldOrder(before, now))
    }

    @Test
    fun `says what waits behind a row`() {
        assertEquals(listOf("No decisions", "1 decision", "3 decisions"), listOf(0, 1, 3).map { waitingLine(it, ScopePage.Decisions) })
        assertEquals(
            listOf("No notifications", "1 notification", "3 notifications"),
            listOf(0, 1, 3).map { waitingLine(it, ScopePage.Mentions) },
        )
    }

    private fun row(key: String, unread: Boolean) =
        InboxRow(issueKey = key, latest = InboxNotice(seq = 1, at = 0, actor = "m", kind = NoticeKind.MENTION), unread = unread)

    private val rows = listOf(row("A-1", true), row("B-1", true), row("A-2", false), row("B-2", false))
    private val onlyA = narrow(rows, { it.issueKey.take(1).lowercase() }, setOf("a")).shown

    @Test
    fun `targets shown rows and counts the hidden ones left as they were`() {
        assertEquals(listOf("A-1"), bulkTargets(onlyA, BulkAction.ReadAll).map { it.issueKey })
        assertEquals(1, untouched(rows, onlyA, BulkAction.ReadAll))
        assertEquals(1, untouched(rows, onlyA, BulkAction.ArchiveRead))
        assertEquals(2, untouched(rows, onlyA, BulkAction.ArchiveAll))
        assertEquals(" · 2 hidden not touched", hiddenNote(2))
        assertEquals("", hiddenNote(0))
    }

    @Test
    fun `opens the next shown row after an archive, also from a row the filter hides`() {
        assertEquals("A-2", nextAfterArchive(onlyA, "A-1"))
        assertEquals("A-1", nextAfterArchive(onlyA, "B-1"))
    }

    @Test
    fun `opens the next shown request after an answer, also from a hidden one`() {
        val entries = onlyA.map { InboxEntry.Group(it.issueKey, it.issueKey, emptyList<AgentRequest>()) }
        assertEquals("A-2", nextEntryId(entries, "A-1"))
        assertEquals("A-1", nextEntryId(entries, "B-1"))
    }
}
