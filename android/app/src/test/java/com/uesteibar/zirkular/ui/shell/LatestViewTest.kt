package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.api.ZkJson
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val PATTERNS = listOf(
    "issue/{key}",
    "request/{id}",
    "project/{id}",
    "project/{id}/epic/{epicId}",
    "project/{id}/view/{viewId}",
    "project/{id}/epics",
    "project/{id}/archived",
    "project/{id}/recurring",
    "project/{id}/recurring/{recurrenceId}",
    "member/{id}",
    "workspace/settings",
)

class LatestViewTest {
    private val fixture = ZkJson.parseToJsonElement(File("../parity/latest-view.json").readText()).jsonObject

    /** The page at [route] as the shell would read it off its back stack. */
    private fun viewOf(route: String, root: Place = Place.MyIssues, mentions: Boolean = false): LatestView? {
        for (pattern in PATTERNS) {
            val names = Regex("\\{(\\w+)}").findAll(pattern).map { it.groupValues[1] }.toList()
            val match = Regex(pattern.replace(Regex("\\{\\w+}"), "([^/]+)")).matchEntire(route) ?: continue
            val args = names.zip(match.groupValues.drop(1)).toMap()
            return latestViewOf(root, pattern, args::get, mentions)
        }
        return latestViewOf(root, route, { null }, mentions)
    }

    private fun replica(): Replica {
        val rows = fixture.getValue("replica").jsonObject
        fun ids(name: String) = rows.getValue(name).jsonArray.map { it.jsonPrimitive.content }
        fun owned(name: String) = rows.getValue(name).jsonObject.mapValues { it.value.jsonPrimitive.content }
        fun member(id: String, revokedAt: Long?) =
            Member(id = id, kind = "human", name = id, short = id, avatar = id, revokedAt = revokedAt)
        return Replica(
            projects = ids("projects").associateWith { Project(it, "ZIR", it, 1, 1) },
            epics = owned("epics").mapValues { (id, p) -> Epic(id = id, projectId = p, name = id, createdAt = 1) },
            views = owned("views").mapValues { (id, p) -> SavedView(id = id, projectId = p, name = id) },
            issues = owned("issues").mapValues { (key, p) ->
                Issue(key = key, projectId = p, number = 1, title = key, status = "todo", creatorId = "m1", createdAt = 1, updatedAt = 1, rank = "a")
            },
            recurrences = owned("recurrences").mapValues { (id, p) ->
                Recurrence(id, p, "daily", "FREQ=DAILY", "rrule", "daily", "UTC", 1, RecurrenceTemplate(title = id), makerId = "m1", createdAt = 1, updatedAt = 1)
            },
            requests = rows.getValue("requests").jsonArray.associate {
                val r = ZkJson.decodeFromJsonElement(AgentRequest.serializer(), it)
                r.id to r
            },
            members = ids("members").associateWith { member(it, null) } + ids("removed").associateWith { member(it, 1) },
        )
    }

    @Test
    fun `a gone page gives way to the same list as on the web`() {
        val me = fixture.getValue("me").jsonPrimitive.content
        val lists = mapOf("my" to Place.MyIssues, "projects" to Place.Projects, "decisions" to Place.Inbox, "members" to Place.Members)
        for (case in fixture.getValue("cases").jsonArray.map { it.jsonObject }) {
            val path = (case["android"] ?: case.getValue("web")).let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: continue
            val list = (case.getValue("list") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val view = viewOf(path)!!
            assertEquals(case.getValue("name").jsonPrimitive.content, list?.let(lists::getValue), view.listInstead(replica(), me))
        }
    }

    @Test
    fun `a page is remembered over the tab it was opened from`() {
        val view = viewOf("issue/ZIR-1", root = Place.Projects)!!
        assertEquals(Place.Projects to "issue/ZIR-1", view.root to view.route)
    }

    @Test
    fun `an id is written into the route as the route reads it`() {
        assertEquals("request/issue%3AZIR-1", viewOf("request/issue:ZIR-1")!!.route)
    }

    @Test
    fun `a place a switch stays on is remembered by itself, with its side of the Inbox`() {
        val view = viewOf("inbox", mentions = true)!!
        assertEquals(Triple(Place.Inbox, null, true), Triple(view.root, view.route, view.mentions))
        assertEquals(Place.Pulse, viewOf("pulse", mentions = true)!!.root)
        assertEquals(false, viewOf("pulse", mentions = true)!!.mentions)
    }

    @Test
    fun `search, connect and invite pages, debug pages and sheets are not remembered`() {
        for (route in listOf("search", "connect-agent", "invite", "components", "sync-debug", "project/p1/agents")) {
            assertNull(route, viewOf(route))
        }
    }

    @Test
    fun `a page that is there opens once, and is watched until the replica is caught up`() {
        assertEquals(RestoreStep.Open(watch = true), restoreStep(opened = false, list = null, caughtUp = false))
        assertEquals(RestoreStep.Open(watch = false), restoreStep(opened = false, list = null, caughtUp = true))
        assertEquals(RestoreStep.Wait, restoreStep(opened = true, list = null, caughtUp = false))
        assertEquals(RestoreStep.Done, restoreStep(opened = true, list = null, caughtUp = true))
    }

    @Test
    fun `a missing page is given up only once the replica is caught up`() {
        for (opened in listOf(false, true)) {
            assertEquals(RestoreStep.Wait, restoreStep(opened, Place.Projects, caughtUp = false))
            assertEquals(RestoreStep.GiveWayTo(Place.Projects), restoreStep(opened, Place.Projects, caughtUp = true))
        }
    }
}
