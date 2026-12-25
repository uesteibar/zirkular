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
    fun `a failed comment comes back even before words that say the same`() {
        val box = box().apply { editor.load("ok") }
        box.putBack(SavedComment("c", "ok"))
        assertEquals("ok\n\nok", box.editor.markdown)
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

    private fun CommentBox.send(text: String): SavedComment {
        editor.load(text)
        return sending()
    }

    @Test
    fun `send empties the bar at once, and keeps its files out of the issue's list`() {
        val box = filled()
        box.sending()
        assertEquals("", box.editor.markdown)
        assertEquals(emptySet<String>(), box.held)
        assertEquals(emptyMap<String, IssueFile>(), box.editor.uploaded.toMap())
        assertNull(box.reply)
        assertEquals(setOf(FILE.id), box.hidden)
    }

    @Test
    fun `a sent comment leaves what was typed since as it is`() {
        val box = box()
        val out = box.send("ok")
        box.editor.load("ok, and one more thing")
        box.sent(out, ok = true) {}
        assertEquals("ok, and one more thing", box.editor.markdown)
        assertEquals(false, box.sending)
    }

    @Test
    fun `a sent comment never comes back, even from state saved before it was sent`() {
        val box = filled()
        val savedBefore = box.save()
        val out = box.sending()
        val savedWhileSending = box.save()
        box.sent(out, ok = true) {}
        assertEquals("", box.editor.markdown)
        assertEquals(emptySet<String>(), box.hidden)
        assertEquals("", box().apply { restore(savedBefore) }.editor.markdown)
        assertEquals("", box().apply { restore(savedWhileSending) }.editor.markdown)
        assertNull(box.save())
    }

    @Test
    fun `a refused comment comes back with its files and reply`() {
        val box = filled()
        var handedOver: SavedComment? = null
        box.sent(box.sending(), ok = false) { handedOver = it }
        assertEquals(TEXT, box.editor.markdown)
        assertEquals(setOf(FILE.id), box.held)
        assertEquals(FILE, box.editor.uploaded[FILE.id])
        assertEquals(REPLY, box.reply)
        assertNull(handedOver)
    }

    @Test
    fun `a refused comment comes back before what was typed since, and the caret stays in that`() {
        val box = box()
        val out = box.send("first\n\nsecond")
        box.editor.load("typed since")
        box.editor.focusChanged(box.editor.doc.blocks.single().id, true)
        box.sent(out, ok = false) {}
        assertEquals("first\n\nsecond\n\ntyped since", box.editor.markdown)
        assertEquals(box.editor.doc.blocks.last().id, box.editor.focusedId)
        assertEquals(box.editor.focusedId, box.editor.focusRequest?.blockId)
    }

    @Test
    fun `two comments on their way each come back once, in the order sent`() {
        val files = listOf("f1", "f2")
        for (ok in listOf(listOf(true, true), listOf(true, false), listOf(false, true), listOf(false, false))) {
            for (ends in listOf(listOf(0, 1), listOf(1, 0))) {
                for (left in listOf(false, true)) {
                    val case = "ok=$ok ends=$ends left=$left"
                    val unsent = UnsentComments()
                    val box = box()
                    val outs = listOf("one", "two").mapIndexed { i, text ->
                        box.held = setOf(files[i])
                        box.send(text)
                    }
                    assertEquals(case, files.toSet(), box.hidden)
                    box.editor.load("typed")
                    box.left = left
                    var handOvers = 0
                    ends.forEach { i ->
                        box.sent(outs[i], ok[i]) {
                            handOvers++
                            unsent.keep("ws/ACME-1", it)
                        }
                    }
                    val failed = listOf("one", "two").filterIndexed { i, _ -> !ok[i] }
                    val expected = (failed + "typed").joinToString("\n\n")
                    val expectedFiles = files.filterIndexed { i, _ -> !ok[i] }.toSet()
                    assertEquals(case, expected, box.editor.markdown)
                    assertEquals(case, expectedFiles, box.held)
                    assertEquals(case, if (left && failed.isNotEmpty()) 1 else 0, handOvers)
                    if (handOvers > 0) {
                        val next = box()
                        next.putBack(unsent.take("ws/ACME-1")!!)
                        assertEquals(case, expected, next.editor.markdown)
                        assertEquals(case, expectedFiles, next.held)
                    }
                }
            }
        }
    }

    @Test
    fun `two comments that say the same and fail both come back`() {
        val box = box()
        val outs = listOf(box.send("ok"), box.send("ok"))
        outs.forEach { box.sent(it, ok = false) {} }
        assertEquals("ok\n\nok", box.editor.markdown)
    }

    @Test
    fun `the reply of the comment sent first wins`() {
        val box = box()
        box.reply = REPLY
        val first = box.send("one")
        box.reply = ReplyTarget("c9", "m9", "Grace")
        val second = box.send("two")
        box.sent(second, ok = false) {}
        box.sent(first, ok = false) {}
        assertEquals(REPLY, box.reply)
    }

    @Test
    fun `a comment that fails after its page was left is there when the issue opens again`() {
        val unsent = UnsentComments()
        val box = filled()
        val out = box.sending()
        box.left = true
        box.sent(out, ok = false) { unsent.keep("ws/ACME-1", it) }
        val next = box().apply { editor.load("typed later") }
        assertNull(unsent.take("ws/ACME-2"))
        next.putBack(unsent.take("ws/ACME-1")!!)
        assertEquals("$TEXT\n\ntyped later", next.editor.markdown)
        assertEquals(setOf(FILE.id), next.held)
        assertEquals(REPLY, next.reply)
        assertNull(unsent.take("ws/ACME-1"))
    }

    @Test
    fun `comments on their way come back after the process died, but for those the server took`() {
        val box = filled()
        val first = box.sending()
        box.send("two")
        box.editor.load("typed")
        val saved = box.save()

        val before = box().apply { restore(saved) }
        assertEquals("$TEXT\n\ntwo\n\ntyped", before.editor.markdown)
        assertEquals(setOf(FILE.id), before.held)
        assertEquals(FILE, before.editor.uploaded[FILE.id])
        assertEquals(REPLY, before.reply)

        box.sent(first, ok = true) {}
        val after = box().apply { restore(saved) }
        assertEquals("two\n\ntyped", after.editor.markdown)
        assertEquals(emptySet<String>(), after.held)
        assertNull(after.reply)
    }

    @Test
    fun `a failed comment sent again never comes back from state saved while it first went`() {
        val box = box()
        val out = box.send("one")
        val saved = box.save()
        box.sent(out, ok = false) {}
        box.sent(box.sending(), ok = true) {}
        assertEquals("", box().apply { restore(saved) }.editor.markdown)
    }

    @Test
    fun `comments too long together for the saved state keep those that fit`() {
        val box = box()
        box.send("x".repeat(MAX_SAVED_CHARS))
        box.send("two")
        box.editor.load("typed")
        val saved = box.save()!!
        assertEquals(true, saved.length < MAX_SAVED_CHARS + 1_000)
        assertEquals("x".repeat(MAX_SAVED_CHARS), box().apply { restore(saved) }.editor.markdown)
    }

    @Test
    fun `text too long for the saved state is left out rather than crash the app`() {
        val box = box().apply { editor.load("x".repeat(MAX_SAVED_CHARS + 1)) }
        assertNull(box.save())
    }

    /** Sends "one" and "two", each with a file, and fails "one" while the page shows. */
    private fun CommentBox.oneFailedTwoOnItsWay(): SavedComment {
        val (one, two) = listOf("one" to "f1", "two" to "f2").map { (text, file) ->
            editor.uploaded[file] = FILE.copy(id = file)
            held = setOf(file)
            send(text)
        }
        sent(one, ok = false) {}
        return two
    }

    private fun assertBar(box: CommentBox, text: String, vararg files: String) {
        assertEquals(text, box.editor.markdown)
        assertEquals(files.toSet(), box.held)
        assertEquals(files.toSet(), box.editor.uploaded.keys.toSet())
    }

    /** Another page is opened (the state is saved), the send of "two" ends, and Back restores the page. */
    private fun backAfterTwoEnded(ok: Boolean, typed: String?): CommentBox {
        val unsent = UnsentComments()
        val box = box()
        val two = box.oneFailedTwoOnItsWay()
        typed?.let { box.editor.load("${box.editor.markdown}\n\n$it") }
        val saved = box.save()
        box.left = true
        box.sent(two, ok) { unsent.keep("k", it) }
        return box().apply {
            restore(saved)
            unsent.take("k")?.let(::putBack)
        }
    }

    @Test
    fun `comments that failed on either side of leaving the page come back once`() {
        assertBar(backAfterTwoEnded(ok = false, typed = null), "one\n\ntwo", "f1", "f2")
        assertBar(backAfterTwoEnded(ok = false, typed = "typed"), "one\n\ntwo\n\ntyped", "f1", "f2")
    }

    @Test
    fun `a comment sent after its page was left is not in the page it goes back to`() {
        assertBar(backAfterTwoEnded(ok = true, typed = null), "one", "f1")
        assertBar(backAfterTwoEnded(ok = true, typed = "typed"), "one\n\ntyped", "f1")
    }

    @Test
    fun `after the process died, a comment on its way comes back after one sent before it`() {
        val box = box()
        val two = box.oneFailedTwoOnItsWay()
        box.editor.load("one\n\ntyped")
        val saved = box.save()
        assertBar(box().apply { restore(saved) }, "one\n\ntwo\n\ntyped", "f1", "f2")
        box.sent(two, ok = true) {}
        assertBar(box().apply { restore(saved) }, "one\n\ntyped", "f1")
    }

    @Test
    fun `failed comments sent from a newer page do not come back in the older one`() {
        val unsent = UnsentComments()
        val box = box()
        val two = box.oneFailedTwoOnItsWay()
        val saved = box.save()
        box.left = true
        box.sent(two, ok = false) { unsent.keep("k", it) }
        val newer = box().apply { putBack(unsent.take("k")!!) }
        newer.sent(newer.sending(), ok = true) {}
        assertBar(box().apply { restore(saved) }, "")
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
            note = "the wording, from legal"
        }
        val saved = form.save()
        val again = form().apply { restore(saved) }
        assertEquals(draft, again.draft)
        assertEquals("Acme banner", again.title)
        assertEquals(TEXT, again.editor.markdown)
        assertEquals(listOf(PendingFile(FILE.id, inline = true)), again.pending.toList())
        assertEquals(listOf("new-label"), again.extraLabels.toList())
        assertEquals(FILE, again.editor.uploaded[FILE.id])
        assertEquals("the wording, from legal", again.note)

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
