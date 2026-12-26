package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.editor.PickedFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val ADA = ReplicaKey("https://zk.test", "ada", "w1")
private val QUOTE = IssueFile("f1", "ACME-1", null, "quote.pdf", 3, "application/pdf", "sha", "ada", 1)

class CommentAttachmentsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val disk = MapDisk()
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })
    private val refusals = mutableListOf<String>()

    /** A new one each time: it finds what is on the disk, as after the page was left or the app was killed. */
    private fun box() = CommentBox(scope, sent, DraftStore(disk).slot(ADA, "ACME-1"))

    private fun CommentBox.attach(answer: suspend () -> WriteResult<IssueFile> = { WriteResult.Ok(QUOTE, emptyList()) }) =
        attach(scope, read = { PickedFile(QUOTE.name, QUOTE.type, ByteArray(3)) }, send = { answer() }, onRefused = refusals::add)

    private fun withFile(text: String = "The quote") = box().apply {
        editor.load(text)
        attach()
        keep()
    }

    @Test
    fun `an attached file goes with the comment though the text does not name it`() {
        val box = withFile()
        assertEquals(listOf(QUOTE), box.attachedFiles)
        val out = box.sending()
        assertEquals(listOf(QUOTE.id), out.owned)
        assertEquals(emptyList<IssueFile>(), box.attachedFiles)
    }

    @Test
    fun `a file taken off does not go, and does not come back`() {
        val box = withFile()
        box.detach(QUOTE.id)
        box.keep()
        assertEquals(emptyList<IssueFile>(), box().attachedFiles)
        assertEquals(emptyList<String>(), box.sending().owned)
    }

    @Test
    fun `a refused send leaves the file and the text`() {
        val box = withFile()
        val out = box.sending()
        box.sent(out, ok = false)
        assertEquals("The quote", box.editor.markdown)
        assertEquals(listOf(QUOTE), box.attachedFiles)
        assertEquals(listOf(QUOTE.id), box.sending().owned)
    }

    @Test
    fun `the file is there when the issue is opened again`() {
        withFile()
        assertEquals(listOf(QUOTE), box().attachedFiles)
    }

    @Test
    fun `a send on its way when the app is killed comes back with its file`() {
        withFile().sending()
        assertEquals(listOf(QUOTE), box().attachedFiles)
    }

    @Test
    fun `leaving the page gives up no attached file`() {
        assertEquals(emptyList<String>(), withFile().takeLoose())
    }

    @Test
    fun `a sign-out deletes the file of a draft, and not one a send on its way names`() {
        val box = withFile()
        assertEquals(mapOf("w1" to setOf(QUOTE.id)), DraftStore(disk).onlyDraftFiles(emptyMap()))
        box.sending()
        assertEquals(emptyMap<String, Set<String>>(), DraftStore(disk).onlyDraftFiles(emptyMap()))
    }

    @Test
    fun `a file the server has no more comes off`() {
        val box = withFile()
        box.takeOff(setOf(QUOTE.id))
        assertEquals(emptyList<IssueFile>(), box.attachedFiles)
        assertEquals("The quote", box.editor.markdown)
    }

    @Test
    fun `nothing is sent while a file is on its way up`() {
        val answer = CompletableDeferred<WriteResult<IssueFile>>()
        val box = box()
        box.editor.load("The quote")
        box.attach { answer.await() }
        assertEquals(listOf(QUOTE.name), box.attaching.map { it.name })
        assertFalse(box.canSend)
        answer.complete(WriteResult.Ok(QUOTE, emptyList()))
        assertEquals(emptyList<String>(), box.attaching.map { it.name })
        assertTrue(box.canSend)
    }

    @Test
    fun `an upload that is cancelled attaches nothing and says nothing`() {
        val answer = CompletableDeferred<WriteResult<IssueFile>>()
        val box = box()
        box.attach { answer.await() }
        box.attaching.single().cancel()
        answer.complete(WriteResult.Ok(QUOTE, emptyList()))
        assertEquals(emptyList<String>(), box.attaching.map { it.name })
        assertEquals(emptyList<IssueFile>(), box.attachedFiles)
        assertEquals(emptyList<String>(), refusals)
    }

    @Test
    fun `a refused upload says why and attaches nothing`() {
        val box = box()
        box.attach { WriteResult.Refused("Too large") }
        assertEquals(listOf("Too large"), refusals)
        assertEquals(emptyList<IssueFile>(), box.attachedFiles)
        assertEquals(emptyList<String>(), box.attaching.map { it.name })
    }

    @Test
    fun `a file alone is not a comment, as the server refuses one with no text`() {
        assertFalse(withFile(text = "").canSend)
    }
}
