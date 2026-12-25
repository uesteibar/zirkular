package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.CONNECTING_WRITE_REASON
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import com.uesteibar.zirkular.ui.inbox.InboxUiState
import com.uesteibar.zirkular.ui.issue.ReplyTarget
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.PendingFile
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val FILE = IssueFile("f1", "ACME-1", null, "acme.png", 3, "image/png", "sha", "m1", 1)
private val REPLY = ReplyTarget("c1", "m2", "Ada")
private const val TEXT = "Ship the **Acme** banner\n\n- one\n- two"

class DraftsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })

    private fun box() = CommentBox(scope, sent)

    @Test
    fun `the newest sent receipts are the ones kept`() {
        val ids = (100..159).map { "id-$it" }
        ids.forEach(sent::add)
        assertEquals(ids.takeLast(50), ids.filter { it in sent })
    }

    @Test
    fun `a failed comment is put back before words that merely contain it`() {
        val failed = SavedComment("c", "ok")
        val cases = mapOf(
            "" to "ok",
            "ok" to "ok",
            "ok\n\nand more" to "ok\n\nand more",
            "ok, thanks, will look" to "ok\n\nok, thanks, will look",
            "looks ok" to "ok\n\nlooks ok",
        )
        cases.forEach { (there, expected) ->
            val box = box().apply { editor.load(there) }
            box.putBack(failed)
            assertEquals("box held '$there'", expected, box.editor.markdown)
        }
    }

    private fun filled() = box().apply {
        editor.load(TEXT)
        held = setOf(FILE.id)
        editor.uploaded[FILE.id] = FILE
        reply = REPLY
    }

    @Test
    fun `a comment comes back after the process died`() {
        val saved = filled().save()
        val again = box().apply { restore(saved) }
        assertEquals(TEXT, again.editor.markdown)
        assertEquals(setOf(FILE.id), again.held)
        assertEquals(REPLY, again.reply)
        assertEquals(FILE, again.editor.uploaded[FILE.id])
    }

    @Test
    fun `a sent comment never comes back, even from state saved before it was sent`() {
        val box = filled()
        val savedWhileSending = box.save()
        box.sent(ok = true) {}
        assertEquals("", box.editor.markdown)
        assertEquals("", box().apply { restore(savedWhileSending) }.editor.markdown)
        assertEquals("", box().apply { restore(box.save()) }.editor.markdown)
    }

    @Test
    fun `a comment that fails on a page still open stays in its box`() {
        val box = filled()
        var handedOver: SavedComment? = null
        box.sent(ok = false) { handedOver = it }
        assertEquals(TEXT, box.editor.markdown)
        assertNull(handedOver)
    }

    @Test
    fun `a comment that fails after its page was left is there when the issue opens again`() {
        val unsent = UnsentComments()
        val box = filled().apply { left = true }
        box.sent(ok = false) { unsent.keep("ws/ACME-1", it) }
        val next = box().apply { editor.load("typed later") }
        assertNull(unsent.take("ws/ACME-2"))
        next.putBack(unsent.take("ws/ACME-1")!!)
        assertEquals("$TEXT\n\ntyped later", next.editor.markdown)
        assertEquals(setOf(FILE.id), next.held)
        assertEquals(REPLY, next.reply)
        assertNull(unsent.take("ws/ACME-1"))
    }

    @Test
    fun `text already in the box is not put in twice`() {
        val box = filled()
        box.putBack(filled().snapshot())
        assertEquals(TEXT, box.editor.markdown)
    }

    @Test
    fun `text too long for the saved state is left out rather than crash the app`() {
        val box = box().apply { editor.load("x".repeat(MAX_SAVED_CHARS + 1)) }
        assertNull(box.save())
    }

    @Test
    fun `a new issue comes back after the process died, and not once it is created`() {
        val preview = RecurrencePreview("FREQ=DAILY", "rrule", "Every day", "UTC", listOf(1L))
        val draft = NewIssueDraft(
            project = "p1", epic = "e1", status = "in_progress", assignee = "m1", due = Due("2026-03-01", "09:00"),
            complexity = "high", labels = listOf("web"), repeat = RepeatDraft("daily", "UTC", preview),
        )
        fun form() = NewIssueForm(scope, sent, NewIssueDraft(project = "other"))
        val form = form().apply {
            this.draft = draft
            title = "Acme banner"
            editor.load(TEXT)
            editor.uploaded[FILE.id] = FILE
            pending += PendingFile(FILE.id, inline = true)
            extraLabels += "new-label"
        }
        val saved = form.save()
        val again = form().apply { restore(saved) }
        assertEquals(draft, again.draft)
        assertEquals("Acme banner", again.title)
        assertEquals(TEXT, again.editor.markdown)
        assertEquals(listOf(PendingFile(FILE.id, inline = true)), again.pending.toList())
        assertEquals(listOf("new-label"), again.extraLabels.toList())
        assertEquals(FILE, again.editor.uploaded[FILE.id])

        form.created()
        assertEquals("", form().apply { restore(saved) }.title)
    }

    @Test
    fun `decision answers come back after the process died`() {
        val draft = DecisionDraft(
            values = mapOf(
                "a" to BlockValue.Choice("o1", "One"),
                "b" to BlockValue.Multi(listOf("x"), listOf("X")),
                "c" to BlockValue.Number(2.5, "€", true),
                "d" to BlockValue.Range(1.0, 2.0),
                "e" to BlockValue.Variants("v"),
                "f" to BlockValue.FreeText("typed"),
                "g" to BlockValue.Approval(false, "why"),
                "h" to BlockValue.Draft(true, "edited", true, "note"),
            ),
            words = "my own words",
        )
        val before = InboxUiState().apply { drafts["r1"] = draft }
        val after = InboxUiState().apply { restoreDrafts(before.savedDrafts()!!) }
        assertEquals(draft, after.drafts["r1"])
    }

    @Test
    fun `an answer leaves the drafts once the server has it, unless a newer one took its place`() {
        val ui = InboxUiState()
        val answer = DecisionDraft(words = "yes")
        ui.drafts["r1"] = answer
        ui.answerTaken("r1", answer)
        assertNull(ui.drafts["r1"])

        ui.drafts["r1"] = DecisionDraft(words = "typed since")
        ui.answerTaken("r1", answer)
        assertEquals("typed since", ui.drafts["r1"]?.words)
    }

    @Test
    fun `a failed send is said in words, with the reason only when the server gave one`() {
        val lost = WriteResult.Refused("Failed to connect to /10.0.2.2:80", offline = true)
        assertEquals("Could not send your comment. You're offline. Your text is still here", notSent("your comment", lost, "Your text is still here"))
        val refused = WriteResult.Refused("comment is too long.", code = "validation")
        assertEquals("Could not send your comment: comment is too long. Your text is kept", notSent("your comment", refused, "Your text is kept"))
        val broken = WriteResult.Refused("unexpected response")
        assertEquals("Could not send your comment. Your text is still here", notSent("your comment", broken, "Your text is still here"))
    }

    @Test
    fun `a write held back while connecting is not called offline`() {
        val early = WriteResult.Refused(CONNECTING_WRITE_REASON, offline = true)
        assertEquals("Could not send your comment. Connecting to server… Your text is still here", notSent("your comment", early, "Your text is still here"))
    }

    @Test
    fun `the New issue sheet says why it kept the text`() {
        val lost = WriteResult.Refused("Failed to connect to /10.0.2.2:80", offline = true)
        assertEquals("Could not create the issue. You're offline. Your text is still here", notCreated("the issue", lost))
        assertEquals("The title is too long", notCreated("the issue", WriteResult.Refused("The title is too long", code = "validation")))
    }
}
