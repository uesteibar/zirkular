package com.uesteibar.zirkular.ui.drafts

import androidx.compose.runtime.snapshots.Snapshot
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.PendingFile
import com.uesteibar.zirkular.ui.repeat.PREVIEW_DEBOUNCE_MS
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime

/* The cases of web/src/shell/newIssueWords.test.tsx, 'a repeat in the words of a new issue', on the form. */

private val OWNER = ReplicaKey("https://zk.test", "ada", "acme")
private val REPLICA = Replica.EMPTY.copy(
    members = listOf(newMember("ada", HUMAN)).associateBy { it.id },
    projects = mapOf("dock" to Project(id = "dock", key = "DOCK", name = "dock", nextNumber = 1, createdAt = 1)),
)

/** A New issue draft as the released app wrote it, with a repeat and words that say another one. */
private const val RELEASED = """{"id":"d1","draft":{"project":"dock","repeat":{"text":"every friday","tz":"Europe/Madrid",""" +
    """"preview":{"rule":"FREQ=WEEKLY","rule_kind":"rrule","sentence":"Every Friday","tz":"Europe/Madrid"}}},""" +
    """"title":"Water every day","text":"","files":[],"pending":[],"extraLabels":[]}"""

private val PICKED = RepeatDraft("every friday", "Europe/Madrid", read("every friday"))

private fun read(text: String) = RecurrencePreview("FREQ=DAILY", "rrule", "Reads $text", "UTC")

@OptIn(ExperimentalCoroutinesApi::class)
class NewIssueRepeatDraftTest {
    private val disk = MapDisk()
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })
    private val asked = mutableListOf<String>()
    private var answer: suspend (String) -> RecurrencePreview = { read(it) }

    private fun slot() = DraftStore(disk).slot(OWNER, NEW_ISSUE_BOX)

    private fun TestScope.open(): NewIssueForm {
        val opening = NewIssueOpening(
            NewIssueDraft("dock"), null, "ada", REPLICA, REPLICA,
            preview = { asked += it.text; answer(it.text) },
            now = { LocalDateTime.parse("2026-12-27T14:00") },
        )
        val form = NewIssueForm(backgroundScope, sent, slot(), opening)
        backgroundScope.launch { form.keepWhileChanging() }
        answered()
        return form
    }

    /** What the sheet does between two touches: it takes the change in, and the server answers. */
    private fun TestScope.answered() {
        repeat(2) {
            Snapshot.sendApplyNotifications()
            runCurrent()
            advanceTimeBy(PREVIEW_DEBOUNCE_MS + 1)
            runCurrent()
        }
    }

    private fun TestScope.write(form: NewIssueForm, title: String = form.title, description: String? = null) {
        form.title = title
        if (description != null) form.editor.load(description)
        answered()
    }

    private fun NewIssueForm.rule() = repeating.repeat?.text
    private fun NewIssueForm.offered() = repeating.offer?.preview?.sentence

    @Test
    fun `words in the title set the repeat, and leave the title that is sent`() = runTest {
        val form = open()
        write(form, "Water the plants every sunday at 9am")
        assertEquals("every sunday at 09:00", form.rule())
        assertEquals("Reads every sunday at 09:00", form.repeating.repeat?.preview?.sentence)
        assertEquals(listOf("every sunday at 09:00"), asked)
        val out = form.outgoing()
        assertEquals("Water the plants", out.title)
        assertEquals("every sunday at 09:00", out.draft.repeat?.text)
        assertNull(out.draft.due)
        assertEquals("the field keeps what was typed", "Water the plants every sunday at 9am", form.title)
    }

    @Test
    fun `a title that is only a repeat stays`() = runTest {
        val form = open()
        write(form, "Every day")
        assertEquals("every day", form.rule())
        assertEquals("Every day", form.outgoing().title)
    }

    @Test
    fun `a create waits for the rule of words that are about to set a repeat`() = runTest {
        val gate = CompletableDeferred<Unit>()
        answer = { gate.await(); read(it) }
        val form = open()
        write(form, "Water every day")
        assertTrue(form.unread())
        assertNull(form.rule())
        val waiting = backgroundScope.async { form.readRule() }
        runCurrent()
        gate.complete(Unit)
        answered()
        assertTrue(waiting.await())
        assertFalse(form.unread())
        assertEquals("every day", form.outgoing().draft.repeat?.text)
    }

    @Test
    fun `a waiting create reads again when the words change`() = runTest {
        val gates = mapOf("every day" to CompletableDeferred<Unit>(), "every monday" to CompletableDeferred())
        answer = { gates.getValue(it).await(); read(it) }
        val form = open()
        write(form, "Water every day")
        val waiting = backgroundScope.async { form.readRule() }
        runCurrent()
        write(form, "Water every monday")
        gates.getValue("every day").complete(Unit)
        answered()
        assertFalse(waiting.isCompleted)
        gates.getValue("every monday").complete(Unit)
        answered()
        assertTrue(waiting.await())
        assertEquals("every monday", form.outgoing().draft.repeat?.text)
    }

    @Test
    fun `closing the sheet while a create waits makes nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        answer = { gate.await(); read(it) }
        val form = open()
        write(form, "Water every day")
        val waiting = backgroundScope.async { form.readRule() }
        runCurrent()
        form.close()
        gate.complete(Unit)
        answered()
        assertFalse(waiting.await())
    }

    @Test
    fun `a read that failed is tried again at the next change`() = runTest {
        answer = { throw IOException("No connection") }
        val form = open()
        write(form, "Water every day")
        assertNull(form.rule())
        answer = { read(it) }
        write(form, "Water the fern every day")
        assertEquals("every day", form.rule())
    }

    @Test
    fun `other words that say the same rule are not read again`() = runTest {
        val form = open()
        write(form, "Water every sunday at 9am")
        write(form, "Water every sunday at 09:00")
        assertEquals(listOf("every sunday at 09:00"), asked)
    }

    @Test
    fun `with no connection nothing is set, and a create makes a plain issue with the words`() = runTest {
        answer = { throw IOException("No connection") }
        val form = open()
        write(form, "Water every sunday")
        assertTrue(form.readRule())
        val out = form.outgoing()
        assertNull(out.draft.repeat)
        assertNull(out.draft.due)
        assertEquals("Water every sunday", out.title)
    }

    @Test
    fun `undone words set no repeat and no date`() = runTest {
        val form = open()
        write(form, "Water every sunday")
        form.undoRepeat()
        answered()
        assertNull(form.rule())
        assertNull(form.due.due)
        assertEquals("Water every sunday", form.outgoing().title)
    }

    @Test
    fun `the description only offers, and accepting sends the text as typed`() = runTest {
        val form = open()
        write(form, "Water", "**Fern** first, every sunday.")
        assertNull(form.rule())
        assertEquals("Reads every sunday", form.offered())
        form.acceptRepeat()
        answered()
        assertEquals("every sunday", form.rule())
        assertEquals("**Fern** first, every sunday.", form.editor.markdown)
        assertEquals("Water", form.outgoing().title)
    }

    @Test
    fun `an offer turned down is not made again`() = runTest {
        val form = open()
        write(form, "Water", "Every sunday.")
        form.refuseRepeat()
        write(form, "Water the fern")
        assertNull(form.offered())
        assertNull(form.rule())
    }

    @Test
    fun `an accepted repeat follows its words as the title is edited, and goes with them`() = runTest {
        val form = open()
        form.pickDue(Due("2027-02-01"))
        write(form, "Water every sunday")
        form.acceptRepeat()
        write(form, "Water every sunday at 9am")
        assertEquals("every sunday at 09:00", form.rule())
        write(form, "Water")
        assertNull(form.rule())
        write(form, "Water every sunday")
        assertNull("accepted again by hand only", form.rule())
    }

    @Test
    fun `a date picked by hand holds the repeat to an offer`() = runTest {
        val form = open()
        form.pickDue(Due("2027-02-01"))
        write(form, "Water every day")
        assertNull(form.rule())
        assertEquals("Reads every day", form.offered())
        assertEquals("2027-02-01", form.due.due?.day)
        assertEquals("Water every day", form.outgoing().title)
        form.acceptRepeat()
        answered()
        assertEquals("every day", form.rule())
        assertEquals("Water", form.outgoing().title)
    }

    @Test
    fun `a file holds the repeat to an offer, until it is off`() = runTest {
        val form = open()
        form.pending.add(PendingFile("f1", inline = false))
        write(form, "Water every day")
        assertNull(form.rule())
        assertEquals("Reads every day", form.offered())
        form.pending.clear()
        answered()
        assertEquals("every day", form.rule())
    }

    @Test
    fun `a picked repeat wins, and the words stay in the title`() = runTest {
        val form = open()
        form.pickRepeat(PICKED)
        write(form, "Water every day")
        assertEquals("every friday", form.rule())
        assertEquals("Water every day", form.outgoing().title)
    }

    @Test
    fun `removing a repeat from words refuses them, and other words set one again`() = runTest {
        val form = open()
        write(form, "Water every day")
        form.pickRepeat(null)
        answered()
        assertNull(form.rule())
        write(form, "Water every monday")
        assertEquals("every monday", form.rule())
    }

    @Test
    fun `a kept draft is read again, and one that was undone stays undone`() = runTest {
        val first = open()
        write(first, "Water every day")
        first.close()
        asked.clear()
        val again = open()
        assertEquals("every day", again.rule())
        assertEquals(listOf("every day"), asked)
        again.undoRepeat()
        answered()
        again.close()
        val last = open()
        assertNull(last.rule())
    }

    @Test
    fun `a saved instance state keeps what was done, with the disk`() = runTest {
        val first = open()
        write(first, "Water", "Every sunday.")
        first.acceptRepeat()
        answered()
        val saved = first.save()
        val again = open()
        again.restore(saved)
        answered()
        assertEquals("every sunday", again.rule())
    }

    @Test
    fun `a repeat in a draft of the released app counts as picked by hand`() = runTest {
        slot().write(RELEASED)
        val form = open()
        assertEquals("every friday", form.rule())
        assertEquals("Water every day", form.outgoing().title)
        assertEquals(emptyList<String>(), asked)
    }
}
