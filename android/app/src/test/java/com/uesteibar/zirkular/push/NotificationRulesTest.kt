package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Workspace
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
        assertEquals(listOf("Requests", "Mentions", "Replies"), PushChannel.entries.map { it.label })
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
