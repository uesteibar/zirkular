package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.ui.views.FilledPicks
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RuleKind
import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newMember
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import java.time.ZoneId
import java.time.ZoneOffset

class NewIssueDraftTest {
    private fun project(id: String, createdAt: Long, owner: String? = null, agents: List<String>? = null) =
        Project(id = id, key = id.uppercase(), name = id, nextNumber = 1, createdAt = createdAt, ownerId = owner,
            agentAccess = if (agents != null) "selected" else null, agents = agents)

    private val replica = Replica.EMPTY.copy(
        members = listOf(newMember("ana", HUMAN), newMember("bo", HUMAN), newMember("tenex", AGENT)).associateBy { it.id },
        projects = listOf(project("zed", 3), project("ana-home", 5, owner = "ana"), project("dock", 1)).associateBy { it.id },
        epics = mapOf("e1" to Epic("e1", "dock", "Launch", createdAt = 1)),
    )

    @Test
    fun `a project page asks for its project, My issues for the personal one assigned to me`() {
        val fromProject = startDraft(replica, me = "ana", project = "zed", onMyIssues = false)
        assertEquals("zed", fromProject.project)
        assertNull(fromProject.assignee)
        assertEquals("todo", fromProject.status)

        val fromMine = startDraft(replica, me = "ana", project = null, onMyIssues = true)
        assertEquals("ana-home", fromMine.project)
        assertEquals("ana", fromMine.assignee)
    }

    @Test
    fun `the filters of the page fill the draft, and what the button asks for wins`() {
        val filled = FilledPicks(status = "in_progress", assignee = "ana", epic = "e1", label = "bug", dueDate = "2026-12-28", complexity = "deep")
        val start = startDraft(replica, "ana", project = "dock", onMyIssues = false, filled = filled)
        assertEquals(
            NewIssueDraft("dock", "e1", "in_progress", "ana", Due("2026-12-28"), "deep", listOf("bug")),
            start,
        )
        val asked = startDraft(replica, "ana", project = "dock", onMyIssues = false, dueDate = "2027-01-02", status = "todo", filled = filled)
        assertEquals("todo" to Due("2027-01-02"), asked.status to asked.due)
        assertNull(startDraft(replica, "ana", project = "zed", onMyIssues = false, filled = filled).epic)
    }

    @Test
    fun `without a personal project the oldest one is the default, and an unknown project falls back to it`() {
        val noPersonal = replica.copy(projects = replica.projects - "ana-home")
        assertEquals("dock", startDraft(noPersonal, "ana", project = null, onMyIssues = false).project)
        assertEquals("dock", startDraft(noPersonal, "ana", project = "gone", onMyIssues = false).project)
    }

    @Test
    fun `a new project clears the epic, and the assignee when that person cannot take issues there`() {
        val draft = NewIssueDraft(project = "dock", epic = "e1", assignee = "bo")
        val toPersonal = draft.withProject(replica, "ana-home")
        assertEquals("ana-home", toPersonal.project)
        assertNull(toPersonal.epic)
        assertNull(toPersonal.assignee)

        val toShared = draft.withProject(replica, "zed")
        assertEquals("bo", toShared.assignee)
    }

    @Test
    fun `picking the same project changes nothing`() {
        val draft = NewIssueDraft(project = "dock", epic = "e1", assignee = "bo")
        assertEquals(draft, draft.withProject(replica, "dock"))
    }

    @Test
    fun `the sheet offers the five open statuses`() {
        assertEquals(listOf("backlog", "todo", "in_progress", "waiting", "in_review"), NEW_ISSUE_STATUSES)
    }

    @Test
    fun `a ticked label is dropped, an unticked one is added`() {
        val draft = NewIssueDraft(project = "dock", labels = listOf("a"))
        assertEquals(listOf("a", "b"), draft.withLabelToggled("b").labels)
        assertEquals(emptyList<String>(), draft.withLabelToggled("a").labels)
    }

    @Test
    fun `create needs a title and waits for uploads and for a send in flight`() {
        assertTrue(canCreate("Fix it", uploading = false, busy = false))
        assertFalse(canCreate("   ", uploading = false, busy = false))
        assertFalse(canCreate("Fix it", uploading = true, busy = false))
        assertFalse(canCreate("Fix it", uploading = false, busy = true))
    }

    @Test
    fun `the issue takes the pictures the text still shows and the files attached, the rest are taken back`() {
        val mine = listOf(PendingFile("a_01", inline = true), PendingFile("removed", inline = true), PendingFile("attached", inline = false))
        val text = "see ![a](/api/files/a_01/a.png) here"
        val sorted = sortPending(mine, text)
        assertEquals(listOf("a_01", "attached"), sorted.link)
        assertEquals(listOf("removed"), sorted.discard)
    }

    @Test
    fun `the request carries the draft, the trimmed title and only what is set`() {
        val draft = NewIssueDraft(
            project = "dock",
            epic = "e1",
            status = "waiting",
            assignee = "bo",
            due = Due("2026-12-23", "15:00"),
            complexity = "mid",
            labels = listOf("x"),
        )
        val body = draft.toRequest(title = "  Fix it ", description = "text", files = listOf("f1"), zone = ZoneId.of("Asia/Tokyo"))
        assertEquals("dock", body.projectId)
        assertEquals("Fix it", body.title)
        assertEquals("waiting", body.status)
        assertEquals("bo", body.assigneeId)
        assertEquals("e1", body.epicId)
        assertEquals(listOf("2026-12-23", "15:00", "Asia/Tokyo"), listOf(body.dueDate, body.dueTime, body.dueTz))
        assertEquals("mid", body.complexity)
        assertEquals(listOf("x"), body.labels)
        assertEquals(listOf("f1"), body.files)

        val dayOnly = NewIssueDraft(project = "dock", due = Due("2026-12-23")).toRequest("T", "", emptyList(), ZoneOffset.UTC)
        assertEquals(listOf("2026-12-23", null, null), listOf(dayOnly.dueDate, dayOnly.dueTime, dayOnly.dueTz))

        val bare = NewIssueDraft(project = "dock").toRequest("T", "", emptyList(), ZoneOffset.UTC)
        assertNull(bare.assigneeId)
        assertNull(bare.dueDate)
        assertNull(bare.complexity)
        assertNull(bare.files)
    }

    @Test
    fun `only an issue created in Waiting asks what it waits for, and a repeating one never does`() {
        val waiting = NewIssueDraft(project = "dock", status = "waiting")
        assertTrue(waiting.asksWhatItWaitsFor())
        assertFalse(waiting.copy(status = "todo").asksWhatItWaitsFor())
        val rule = RepeatDraft("daily", "UTC", RecurrencePreview("FREQ=DAILY", RuleKind.RRULE, "Every day", "UTC"))
        assertFalse(waiting.copy(repeat = rule).asksWhatItWaitsFor())
    }

    @Test
    fun `the note goes with a create in Waiting only, trimmed, and a blank one is none`() {
        val waiting = NewIssueDraft(project = "dock", status = "waiting")
        fun note(draft: NewIssueDraft, note: String?) = draft.toRequest("T", "", emptyList(), ZoneOffset.UTC, note).note
        assertEquals("the wording, from legal", note(waiting, "  the wording, from legal "))
        assertNull(note(waiting, "   "))
        assertNull(note(waiting.copy(status = "todo"), "the wording, from legal"))
    }

    @Test
    fun `startDraft presets the due day when opened from Daily`() {
        val fromDaily = startDraft(replica, me = "ana", project = null, onMyIssues = true, dueDate = "2026-12-21")
        assertEquals("ana-home", fromDaily.project)
        assertEquals("ana", fromDaily.assignee)
        assertEquals(Due("2026-12-21"), fromDaily.due)
    }

    @Test
    fun `a draft that repeats makes a recurrence of the sheet's fields, sending only those set`() {
        val preview = RecurrencePreview("FREQ=DAILY", RuleKind.RRULE, "Every day", "Asia/Tokyo", listOf(1L))
        val draft = NewIssueDraft(project = "dock", assignee = "bo", complexity = "low", labels = listOf("ops"), repeat = RepeatDraft("every day", "Asia/Tokyo", preview))
        assertEquals(
            NewRecurrence(text = "every day", tz = "Asia/Tokyo", title = "Water the plants", assigneeId = "bo", complexity = "low", labels = listOf("ops")),
            draft.toRecurrence(" Water the plants ", description = ""),
        )
        val bare = NewIssueDraft(project = "dock", epic = "e1", repeat = RepeatDraft("every day", null, preview))
        assertEquals(
            NewRecurrence(text = "every day", title = "Plants", description = "With **care**", epicId = "e1"),
            bare.toRecurrence("Plants", description = "With **care**"),
        )
    }

    @Test
    fun `the sheet starts in the board column it opens from, and in Todo from one it does not offer`() {
        assertEquals("backlog", sheetStatus("backlog"))
        assertEquals("waiting", sheetStatus("waiting"))
        assertEquals("todo", sheetStatus("done"))
        assertEquals("todo", sheetStatus("canceled"))
        assertNull(sheetStatus(null))
    }
}
