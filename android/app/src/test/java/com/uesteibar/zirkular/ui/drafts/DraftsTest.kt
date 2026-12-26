package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.CONNECTING_WRITE_REASON
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.editor.PickedFile
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import com.uesteibar.zirkular.ui.inbox.InboxUiState
import com.uesteibar.zirkular.ui.issue.ReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

private val FILE = IssueFile("f1", "ACME-1", null, "acme.png", 3, "image/png", "sha", "m1", 1)
private val REPLY = ReplyTarget("c1", "m2", "Ada")
private const val TEXT = "Ship the **Acme** banner\n\n- one\n- two"

class DraftsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })

    private val disk = MapDisk()

    /** The bar of one issue, over one disk: a second one finds what the first has written. */
    private fun box() = CommentBox(scope, sent, DraftStore(disk).slot(ReplicaKey("https://zk.test", "ada", "acme"), "ACME-1"))

    /** The disk as it is now, to put back later: an app that died before its next write. */
    private fun kept(): Map<String, String> = disk.entries.toMap()

    private fun boxOver(entries: Map<String, String>): CommentBox {
        disk.entries.clear()
        disk.entries.putAll(entries)
        return box()
    }

    @Test
    fun `the newest sent receipts are the ones kept`() {
        val ids = (100..159).map { "id-$it" }
        ids.forEach(sent::add)
        assertEquals(ids.takeLast(50), ids.filter { it in sent })
    }

    @Test
    fun `a failed comment comes back even before words that say the same`() {
        val box = box()
        val out = box.send("ok")
        box.editor.load("ok")
        box.sent(out, ok = false)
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
        filled().keep()
        val again = box()
        assertEquals(TEXT, again.editor.markdown)
        assertEquals(setOf(FILE.id), again.held)
        assertEquals(REPLY, again.reply)
        assertEquals(FILE, again.editor.uploaded[FILE.id])
    }

    private val picture = IssueFile("a_1f", "ACME-1", null, "acme.png", 3, "image/png", "sha", "m1", 1)
    private val other = picture.copy(id = "a_2e", name = "plan.png")

    private fun withPictures() = box().apply {
        editor.load("Look ![acme.png](/api/files/a_1f/acme.png) here ![plan.png](/api/files/a_2e/plan.png)")
        listOf(picture, other).forEach { editor.uploaded[it.id] = it }
        held = setOf(picture.id, other.id)
        keep()
    }

    @Test
    fun `a gone picture is taken out of a comment, which keeps its text and says so`() {
        val box = withPictures()
        box.takeOff(setOf(picture.id, "a_9"))
        assertEquals("Look  here ![plan.png](/api/files/a_2e/plan.png)", box.editor.markdown)
        assertEquals(setOf(other.id), box.held)
        assertEquals("acme.png is no longer on the server, so it was taken off. Your text is kept.", box.note)
        assertEquals(setOf(other.id), box().held)
        box.sending()
        assertNull(box.note)
    }

    @Test
    fun `leaving a comment gives up the pictures its text no longer shows`() {
        val box = withPictures()
        box.editor.load("Look ![plan.png](/api/files/a_2e/plan.png)")
        assertEquals(listOf(picture.id), box.takeLoose())
        assertEquals(setOf(other.id), box().held)
        assertEquals(emptyList<String>(), box.takeLoose())
    }

    @Test
    fun `a comment on its way keeps its pictures`() {
        val box = withPictures()
        box.sending()
        assertEquals(emptyList<String>(), box.takeLoose())
    }

    @Test
    fun `two files gone are named together`() {
        assertEquals(
            "a.png, b.png are no longer on the server, so they were taken off. Your text is kept.",
            goneNote(listOf("a.png", "b.png")),
        )
    }

    private fun CommentBox.send(text: String): SavedComment {
        editor.load(text)
        return sending()
    }

    /** Sends what the bar holds and loses it: it comes back. Returns the key it went out with. */
    private fun CommentBox.lose(): String {
        val out = sending()
        sent(out, ok = false)
        return out.send!!.key
    }

    @Test
    fun `a failed comment is sent again with its key, also after a restart`() {
        val first = filled().lose()
        assertEquals(first, box().lose())
    }

    @Test
    fun `changed text, files or reply make a failed comment a new one`() {
        val box = filled()
        var key = box.lose()
        listOf(
            { box.editor.load("Another thought") },
            { box.attach(scope, { PickedFile(FILE.name, FILE.type, ByteArray(3)) }, { WriteResult.Ok(FILE, emptyList()) }, {}) },
            { box.detach(FILE.id) },
            { box.reply = null },
        ).forEach { change ->
            change()
            val next = box.lose()
            assertNotEquals(key, next)
            key = next
        }
    }

    @Test
    fun `a bar that was emptied forgets the key`() {
        val box = box()
        box.editor.load(TEXT)
        val first = box.lose()
        box.editor.load("")
        box.keep()
        box.editor.load(TEXT)
        assertNotEquals(first, box.lose())
    }

    @Test
    fun `the same words after a comment that went are another comment`() {
        val box = box()
        box.editor.load("ok")
        val first = box.lose()
        val out = box.sending()
        assertEquals(first, out.send?.key)
        box.sent(out, ok = true)
        box.editor.load("ok")
        assertNotEquals(first, box.sending().send?.key)
    }

    @Test
    fun `a comment on its way when the app died comes back with its key`() {
        val first = filled().sending().send!!.key
        assertEquals(first, box().sending().send?.key)
    }

    @Test
    fun `a draft stored before comments had keys still loads`() {
        DraftStore(disk).slot(ReplicaKey("https://zk.test", "ada", "acme"), "ACME-1")
            .write("""{"going":[],"draft":{"id":"old","text":"ok"}}""")
        val box = box()
        assertEquals("ok", box.editor.markdown)
        assertNotNull(box.sending().send)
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
        box.sent(out, ok = true)
        assertEquals("ok, and one more thing", box.editor.markdown)
        assertEquals(false, box.sending)
    }

    @Test
    fun `a sent comment never comes back, even from a disk written before it was sent`() {
        val box = filled()
        box.keep()
        val before = kept()
        val out = box.sending()
        val whileSending = kept()
        box.sent(out, ok = true)
        assertEquals("", box.editor.markdown)
        assertEquals(emptySet<String>(), box.hidden)
        assertEquals(emptyMap<String, String>(), kept())
        assertEquals("", boxOver(before).editor.markdown)
        assertEquals("", boxOver(whileSending).editor.markdown)
    }

    @Test
    fun `a refused comment comes back with its files and reply`() {
        val box = filled()
        box.sent(box.sending(), ok = false)
        assertEquals(TEXT, box.editor.markdown)
        assertEquals(setOf(FILE.id), box.held)
        assertEquals(FILE, box.editor.uploaded[FILE.id])
        assertEquals(REPLY, box.reply)
    }

    @Test
    fun `a refused comment comes back before what was typed since, and the caret stays in that`() {
        val box = box()
        val out = box.send("first\n\nsecond")
        box.editor.load("typed since")
        box.editor.focusChanged(box.editor.doc.blocks.single().id, true)
        box.sent(out, ok = false)
        assertEquals("first\n\nsecond\n\ntyped since", box.editor.markdown)
        assertEquals(box.editor.doc.blocks.last().id, box.editor.focusedId)
        assertEquals(box.editor.focusedId, box.editor.focusRequest?.blockId)
    }

    @Test
    fun `two comments on their way each come back once, in the order sent`() {
        val files = listOf("f1", "f2")
        for (ok in listOf(listOf(true, true), listOf(true, false), listOf(false, true), listOf(false, false))) {
            for (ends in listOf(listOf(0, 1), listOf(1, 0))) {
                val case = "ok=$ok ends=$ends"
                disk.entries.clear()
                val box = box()
                val outs = listOf("one", "two").mapIndexed { i, text ->
                    box.held = setOf(files[i])
                    box.send(text)
                }
                assertEquals(case, files.toSet(), box.hidden)
                box.editor.load("typed")
                ends.forEach { i -> box.sent(outs[i], ok[i]) }
                val failed = listOf("one", "two").filterIndexed { i, _ -> !ok[i] }
                val expected = (failed + "typed").joinToString("\n\n")
                val expectedFiles = files.filterIndexed { i, _ -> !ok[i] }.toSet()
                assertEquals(case, expected, box.editor.markdown)
                assertEquals(case, expectedFiles, box.held)
                // The page was left before the sends ended: the next one reads the same from disk.
                val next = box()
                assertEquals(case, expected, next.editor.markdown)
                assertEquals(case, expectedFiles, next.held)
            }
        }
    }

    @Test
    fun `two comments that say the same and fail both come back`() {
        val box = box()
        val outs = listOf(box.send("ok"), box.send("ok"))
        outs.forEach { box.sent(it, ok = false) }
        assertEquals("ok\n\nok", box.editor.markdown)
    }

    @Test
    fun `the reply of the comment sent first wins`() {
        val box = box()
        box.reply = REPLY
        val first = box.send("one")
        box.reply = ReplyTarget("c9", "m9", "Grace")
        val second = box.send("two")
        box.sent(second, ok = false)
        box.sent(first, ok = false)
        assertEquals(REPLY, box.reply)
    }

    @Test
    fun `comments on their way come back after the app died, but for those the server took`() {
        val box = filled()
        val first = box.sending()
        box.send("two")
        box.editor.load("typed")
        box.keep()
        val whileSending = kept()

        val before = boxOver(whileSending)
        assertEquals("$TEXT\n\ntwo\n\ntyped", before.editor.markdown)
        assertEquals(setOf(FILE.id), before.held)
        assertEquals(FILE, before.editor.uploaded[FILE.id])
        assertEquals(REPLY, before.reply)

        sent.add(first.id)
        val after = boxOver(whileSending)
        assertEquals("two\n\ntyped", after.editor.markdown)
        assertEquals(emptySet<String>(), after.held)
        assertNull(after.reply)
    }

    @Test
    fun `a failed comment sent again never comes back from a disk written while it first went`() {
        val box = box()
        val out = box.send("one")
        val whileSending = kept()
        box.sent(out, ok = false)
        box.sent(box.sending(), ok = true)
        assertEquals("", boxOver(whileSending).editor.markdown)
    }

    /** Sends "one" and "two", each with a file, and fails "one" while the page shows. */
    private fun CommentBox.oneFailedTwoOnItsWay(): SavedComment {
        val (one, two) = listOf("one" to "f1", "two" to "f2").map { (text, file) ->
            editor.uploaded[file] = FILE.copy(id = file)
            held = setOf(file)
            send(text)
        }
        sent(one, ok = false)
        return two
    }

    private fun assertBar(box: CommentBox, text: String, vararg files: String) {
        assertEquals(text, box.editor.markdown)
        assertEquals(files.toSet(), box.held)
        assertEquals(files.toSet(), box.editor.uploaded.keys.toSet())
    }

    @Test
    fun `after the app died, a comment on its way comes back after one sent before it`() {
        val box = box()
        val two = box.oneFailedTwoOnItsWay()
        box.editor.load("one\n\ntyped")
        box.keep()
        val whileSending = kept()
        assertBar(boxOver(whileSending), "one\n\ntwo\n\ntyped", "f1", "f2")
        sent.add(two.id)
        assertBar(boxOver(whileSending), "one\n\ntyped", "f1")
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
