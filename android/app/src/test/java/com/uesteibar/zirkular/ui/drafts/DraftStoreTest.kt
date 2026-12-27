package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import java.io.IOException
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.issue.ReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** No server to read a repeat rule. */
val NO_SERVER: suspend (RecurrencePreviewBody) -> RecurrencePreview = { throw IOException("No connection") }

class MapDisk : DraftDisk {
    val entries = mutableMapOf<String, String>()

    override fun read(key: String) = entries[key]

    override fun write(key: String, value: String?) {
        if (value == null) entries.remove(key) else entries[key] = value
    }

    override fun keys() = entries.keys.toSet()
}

private val ADA = ReplicaKey("https://zk.test", "ada", "acme")
private val PICTURE = IssueFile("f1", "ACME-1", null, "acme.png", 3, "image/png", "sha", "ada", 1)

class DraftStoreTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val disk = MapDisk()
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })

    /** A new store each time: what a box finds is what is on the disk, as after the app was swiped away. */
    private fun box(owner: ReplicaKey = ADA, issue: String = "ACME-1") =
        CommentBox(scope, sent, DraftStore(disk).slot(owner, issue))

    private fun written() = box().apply {
        editor.load("Half a thought")
        editor.uploaded[PICTURE.id] = PICTURE
        held = setOf(PICTURE.id)
        reply = ReplyTarget("c1", "lin", "Lin")
        keep()
    }

    @Test
    fun `a comment is there when its issue is opened again`() {
        written()
        val again = box()
        assertEquals("Half a thought", again.editor.markdown)
        assertEquals(setOf(PICTURE.id), again.held)
        assertEquals(PICTURE, again.editor.uploaded[PICTURE.id])
        assertEquals(ReplyTarget("c1", "lin", "Lin"), again.reply)
    }

    @Test
    fun `no other member, workspace, server or issue sees it`() {
        written()
        val others = listOf(
            box(ADA.copy(memberId = "lin")),
            box(ADA.copy(workspaceId = "umbrella")),
            box(ADA.copy(server = "https://other.test")),
            box(issue = "ACME-2"),
        )
        others.forEach { assertEquals("", it.editor.markdown) }
    }

    @Test
    fun `an emptied box leaves no draft`() {
        val box = written()
        box.editor.load("")
        box.held = emptySet()
        box.reply = null
        box.keep()
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `a sign-out empties the store, and a send that ends later writes nothing back`() {
        val store = DraftStore(disk)
        val box = CommentBox(scope, sent, store.slot(ADA, "ACME-1"))
        box.editor.load("on its way")
        val out = box.sending()
        store.clear()
        box.sent(out, ok = false)
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `signing in as another member drops what the one before left`() {
        written()
        DraftStore(disk).keepOnly(ADA.copy(workspaceId = "umbrella"))
        assertEquals("Half a thought", box().editor.markdown)
        DraftStore(disk).keepOnly(ADA.copy(memberId = "lin"))
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `a draft that cannot be read or written is lost, not the app`() {
        written()
        disk.entries.keys.toList().forEach { disk.entries[it] = """{"an":"older shape"}""" }
        assertEquals("", box().editor.markdown)

        val full = object : DraftDisk by disk {
            override fun read(key: String): String = error("no disk")
            override fun write(key: String, value: String?): Unit = error("no disk")
        }
        val box = CommentBox(scope, sent, DraftStore(full).slot(ADA, "ACME-1"))
        box.editor.load("typed")
        box.keep()
        assertEquals("typed", box.editor.markdown)
    }
}
