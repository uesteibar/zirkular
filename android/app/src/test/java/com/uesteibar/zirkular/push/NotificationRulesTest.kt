package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.api.Workspace
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationRulesTest {
    private fun show(
        issue: String = "ZIR-12",
        count: Int = 1,
        alert: Boolean = true,
        kind: PushKind = PushKind.Mention,
        open: PushOpen = PushOpen.Issue(issue),
        workspace: String? = null,
    ) = PushMessage.Show(issue, "Ship push", count, alert, PushNewest(kind, "Tenex", "Look, @Ada"), open, workspace)

    @Test
    fun `title is the key and the issue title, text is who said what`() {
        val spec = NotificationRules.specFor(show())

        assertEquals("ZIR-12 Ship push", spec.title)
        assertEquals("Tenex: Look, @Ada", spec.text)
    }

    @Test
    fun `more than one open item adds how many are new`() {
        assertEquals("Tenex: Look, @Ada · 3 new", NotificationRules.specFor(show(count = 3)).text)
        assertEquals("Tenex: Look, @Ada", NotificationRules.specFor(show(count = 1)).text)
    }

    @Test
    fun `the tag is the issue key and the id never changes for a key`() {
        val a = NotificationRules.specFor(show("ZIR-12"))
        val b = NotificationRules.specFor(show("ZIR-12", count = 4, alert = false))

        assertEquals("ZIR-12", a.tag)
        assertEquals(a.id, b.id)
        assertEquals(a.id, NotificationRules.idFor("ZIR-12"))
        assertNotEquals(a.id, NotificationRules.idFor("ZIR-13"))
        assertNotEquals(NotificationRules.SUMMARY_ID, a.id)
    }

    @Test
    fun `the same key in two workspaces is two notifications, each opening its own`() {
        val home = NotificationRules.specFor(show("ZIR-12", workspace = "home"))
        val work = NotificationRules.specFor(show("ZIR-12", workspace = "work", open = PushOpen.Request("r_9f2")))

        assertNotEquals(home.tag, work.tag)
        assertNotEquals(home.id, work.id)
        assertEquals("zirkular://w/home/issue/ZIR-12", home.link)
        assertEquals("zirkular://w/work/request/r_9f2", work.link)
        assertEquals(home.tag, NotificationRules.tagFor(PushMessage.Clear("ZIR-12", "home")))
    }

    @Test
    fun `a notification says its workspace only when another one is open`() {
        val home = Workspace("ws_1", "home", "Home")
        val work = Workspace("ws_2", "work", "Work")
        val mine = listOf(home, work)

        assertEquals("Work", NotificationRules.otherWorkspace("work", open = home, mine))
        assertEquals(null, NotificationRules.otherWorkspace("home", open = home, mine))
        assertEquals(null, NotificationRules.otherWorkspace(null, open = home, mine))
        // Joined since this phone last asked: the slug is all it knows.
        assertEquals("lab", NotificationRules.otherWorkspace("lab", open = home, mine))
        assertEquals("Work", NotificationRules.specFor(show(workspace = "work"), from = "Work").workspace)
    }

    @Test
    fun `the kind of the newest item picks the channel`() {
        assertEquals(PushChannel.Requests, NotificationRules.specFor(show(kind = PushKind.Request)).channel)
        assertEquals(PushChannel.Mentions, NotificationRules.specFor(show(kind = PushKind.Mention)).channel)
        assertEquals(PushChannel.Replies, NotificationRules.specFor(show(kind = PushKind.Reply)).channel)
        assertEquals(listOf("Requests", "Mentions", "Replies", "Due times"), PushChannel.entries.map { it.label })
    }

    /** The table that also holds the browser's words and the desktop app's: web/src/push/sw.test.ts. */
    private val due = ZkJson.parseToJsonElement(File("../parity/reminder-words.json").readText()).jsonObject.getValue("cases").jsonArray

    private fun JsonElement.field(name: String) = jsonObject.getValue(name).jsonPrimitive

    private fun reminder(case: JsonElement): NotificationSpec {
        fun at(name: String) = Instant.parse(case.field(name).content)
        val key = case.field("key").content
        val show = PushMessage.Show(
            key, "Water the plants", case.field("count").int, alert = true,
            PushNewest(PushKind.Due, "", "Due now · 04:44", actorId = "", dueAt = at("due_at").toEpochMilli()),
            PushOpen.Issue(key),
        )
        return NotificationRules.specFor(show, clock = Clock.fixed(at("now"), ZoneId.of(case.field("zone").content)))
    }

    @Test
    fun `a reminder says when it was due by this phone, then the key`() {
        val cases = due.map { it.field("name").content to it }

        assertEquals(cases.map { (name, case) -> name to case.field("body").content }, cases.map { (name, case) -> name to reminder(case).text })
    }

    @Test
    fun `a reminder is titled with the issue alone, sounds on its own channel and opens the issue`() {
        val spec = reminder(due.first())

        assertEquals("Water the plants", spec.title)
        assertEquals(PushChannel.Due, spec.channel)
        assertEquals(false, spec.silent)
        assertEquals("zirkular://issue/HOM-14", spec.link)
    }

    @Test
    fun `requests and due times come in over what is on screen, the others do not`() {
        assertEquals(listOf(PushChannel.Requests, PushChannel.Due), PushChannel.entries.filter { it.urgent })
    }

    @Test
    fun `a silent show stays silent and an alerting one may sound again`() {
        assertEquals(true, NotificationRules.specFor(show(alert = false)).onlyAlertOnce)
        assertEquals(false, NotificationRules.specFor(show(alert = true)).onlyAlertOnce)
        assertEquals(true, NotificationRules.specFor(show(alert = false)).silent)
        assertEquals(false, NotificationRules.specFor(show(alert = true)).silent)
    }

    @Test
    fun `a tap opens the issue or the request through a link the app already handles`() {
        assertEquals("zirkular://issue/ZIR-12", NotificationRules.specFor(show("ZIR-12")).link)
        assertEquals("zirkular://request/r_9f2", NotificationRules.specFor(show(count = 1, kind = PushKind.Request, open = PushOpen.Request("r_9f2"))).link)
    }

    @Test
    fun `the summary says how many issues are up, and goes when none is`() {
        assertEquals("1 issue", NotificationRules.summaryText(1))
        assertEquals("3 issues", NotificationRules.summaryText(3))
        assertEquals(true, NotificationRules.summaryNeeded(1))
        assertEquals(false, NotificationRules.summaryNeeded(0))
    }

    @Test
    fun `clearing counts what is left without the one cleared`() {
        val up = listOf("ZIR-1", "ZIR-2")

        assertEquals(1, NotificationRules.remainingAfterClear(up, "ZIR-1"))
        assertEquals(0, NotificationRules.remainingAfterClear(listOf("ZIR-1"), "ZIR-1"))
        assertEquals(2, NotificationRules.remainingAfterClear(up, "ZIR-9"))
    }
}
