package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

private val OWNER = ReplicaKey("https://zk.test", "ada", "acme")
private val REPLICA = Replica.EMPTY.copy(
    members = listOf(newMember("ada", HUMAN)).associateBy { it.id },
    projects = mapOf("dock" to Project(id = "dock", key = "DOCK", name = "dock", nextNumber = 1, createdAt = 1)),
)

/** A New issue draft as the released app wrote it, with a due date and none of what is new. */
private const val RELEASED = """{"id":"d1","draft":{"project":"dock","due":{"day":"2027-03-09"}},"title":"Send it friday",""" +
    """"text":"","files":[],"pending":[],"extraLabels":[]}"""

class NewIssueDueDraftTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val disk = MapDisk()
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })
    private var clock = LocalDateTime.parse("2026-12-27T14:00")

    private fun slot() = DraftStore(disk).slot(OWNER, NEW_ISSUE_BOX)

    private fun open(day: String? = null, confirmed: Replica = REPLICA) = NewIssueForm(
        scope, sent, slot(),
        NewIssueOpening(NewIssueDraft("dock", due = day?.let(::Due)), day, "ada", REPLICA, confirmed, now = { clock }),
    )

    private fun NewIssueForm.write(title: String = this.title, description: String? = null) = apply {
        this.title = title
        if (description != null) editor.load(description)
        keep()
    }

    private fun NewIssueForm.date() = due.due?.day
    private fun NewIssueForm.offered() = due.offer?.words?.day

    @Test
    fun `words in the title set the date, and leave the title that is sent`() {
        val form = open().write("Send the invoice friday at 3pm")
        assertEquals(Due("2027-01-01", "15:00"), form.due.due)
        val out = form.outgoing()
        assertEquals("Send the invoice", out.title)
        assertEquals(Due("2027-01-01", "15:00"), out.draft.due)
        assertEquals("the field keeps what was typed", "Send the invoice friday at 3pm", form.title)
    }

    @Test
    fun `words in the description only offer a date, and accepting sends it with the description as typed`() {
        val form = open().write("Send the invoice", "**Report** first, send it by friday.")
        assertEquals("2027-01-01", form.offered())
        assertNull(form.date())
        form.acceptDue()
        assertEquals("2027-01-01", form.date())
        assertNull(form.offered())
        assertEquals("**Report** first, send it by friday.", form.editor.markdown)
        assertEquals("Send the invoice", form.outgoing().title)
    }

    @Test
    fun `words undone or turned down are not read again`() {
        val form = open().write("Send it friday", "By Jan 15")
        form.undoDue()
        assertNull(form.date())
        assertEquals("2027-01-15", form.offered())
        form.refuseDue()
        assertNull(form.offered())
        assertEquals("Send it friday", form.outgoing().title)
    }

    @Test
    fun `a date picked by hand stays, no due date included, and the title keeps its words`() {
        val form = open().write("Send it friday")
        form.pickDue(null)
        assertNull(form.date())
        form.write("Send it monday")
        assertNull(form.date())
        form.pickDue(Due("2027-02-01"))
        assertEquals("2027-02-01", form.date())
        assertEquals("Send it monday", form.outgoing().title)
    }

    @Test
    fun `no words are read while it repeats, and they are once the repeat is taken off`() {
        val form = open().write("Send it friday")
        form.draft = form.draft.copy(repeat = RepeatDraft("every week", "UTC", RecurrencePreview("FREQ=WEEKLY", "rrule", "Every week", "UTC")))
        assertNull(form.date())
        assertEquals("Send it friday", form.outgoing().title)
        form.draft = form.draft.copy(repeat = null)
        assertEquals("2027-01-01", form.date())
    }

    @Test
    fun `an accepted date follows its words as the description is edited, and goes with them`() {
        val form = open().write("Invoice", "Send it by Jan 1")
        form.acceptDue()
        form.write(description = "Send it by Jan 15")
        assertEquals("2027-01-15", form.date())
        form.write(description = "Send it")
        assertNull(form.date())
        form.write(description = "Send it by Jan 15")
        assertNull("written again it is only offered", form.date())
        assertEquals("2027-01-15", form.offered())
    }

    @Test
    fun `a kept draft opens with what was done, and its words are read on the day it is opened`() {
        val first = open().write("Pay tomorrow", "Or by friday")
        assertEquals("2026-12-28", first.date())
        clock = LocalDateTime.parse("2026-12-29T09:00")
        assertEquals("2026-12-30", open().date())

        open().apply { undoDue() }.apply { acceptDue() }.keep()
        val again = open()
        assertEquals("2027-01-01", again.date())
        assertEquals("Pay tomorrow", again.outgoing().title)
    }

    @Test
    fun `opening a draft on another day does not write it`() {
        open().write("Pay tomorrow")
        val before = disk.entries.toMap()
        clock = LocalDateTime.parse("2026-12-29T09:00")
        open().keep()
        assertEquals(before, disk.entries)
    }

    @Test
    fun `a date picked by hand is kept with the draft`() {
        open().write("Send it friday").apply { pickDue(Due("2027-02-01")) }.keep()
        assertEquals("2027-02-01", open().date())
    }

    @Test
    fun `a draft of the released app opens, and its date counts as picked by hand`() {
        slot().write(RELEASED)
        val form = open()
        assertEquals("Send it friday", form.title)
        assertEquals("2027-03-09", form.date())
        assertEquals("Send it friday", form.outgoing().title)
    }

    @Test
    fun `the day the sheet is opened for wins over an accepted date, and words in the title over that day`() {
        open().write("Invoice", "By Jan 15").apply { acceptDue() }.keep()
        val daily = open(day = "2027-01-02")
        assertEquals("2027-01-02", daily.date())
        daily.write("Invoice friday")
        assertEquals("2027-01-01", daily.date())
        daily.undoDue()
        assertEquals("2027-01-02", daily.date())
    }

    @Test
    fun `a killed app gets the sheet back with what was done about its date`() {
        val form = open().write("Send it friday", "By Jan 15")
        form.undoDue()
        form.acceptDue()
        // The sheet keeps the draft on each change.
        form.keep()
        val saved = form.save()
        val again = open().apply { restore(saved) }
        assertEquals("2027-01-15", again.date())
        assertEquals("Send it friday", again.outgoing().title)

        // With nothing worth a draft on disk, the saved state alone has it.
        disk.entries.clear()
        val bare = open().apply { pickDue(Due("2027-02-01")) }.apply { keep() }
        assertEquals("2027-02-01", open().apply { restore(bare.save()) }.date())
    }

    @Test
    fun `a discarded draft comes back with its date, and keeps what was turned down since`() {
        val form = open().write("Send it friday")
        form.undoDue()
        val gone = form.discard()!!
        form.write("Call monday")
        form.undoDue()
        form.takeBack(gone)
        assertEquals("Send it friday", form.title)
        assertNull(form.date())
        form.write("Call monday")
        assertNull(form.date())
    }

    @Test
    fun `a create is noted by the title that was sent`() {
        val form = open().write("Send the invoice friday")
        assertEquals("Send the invoice", form.sending(REPLICA, REPLICA).title)
        assertEquals("a create that fails leaves the words", "Send the invoice friday", form.title)

        val made = Issue(
            key = "DOCK-1", projectId = "dock", number = 1, rank = "a", title = "Send the invoice", status = "todo", creatorId = "ada",
            createdAt = 1, updatedAt = 1,
        )
        assertEquals("", open(confirmed = REPLICA.copy(issues = mapOf(made.key to made))).title)
    }

    @Test
    fun `midnight passing with the sheet open moves a date that words set`() {
        val form = open().write("Pay tomorrow")
        clock = LocalDateTime.parse("2026-12-28T00:00")
        form.readAgain()
        assertEquals("2026-12-29", form.date())
    }
}
