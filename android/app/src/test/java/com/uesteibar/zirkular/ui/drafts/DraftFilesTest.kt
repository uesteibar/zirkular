package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.PendingFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

private val ACME = ReplicaKey("https://zk.test", "ada", "w_acme")
private val HOME = ACME.copy(workspaceId = "w_home")

private fun file(id: String, issue: String = "", comment: String? = null) =
    IssueFile(id, issue, comment, "$id.png", 3, "image/png", "sha", "ada", 1)

class DraftFilesTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })
    private val store = DraftStore(MapDisk())

    private fun comment(owner: ReplicaKey, issue: String, vararg files: String) =
        CommentBox(scope, sent, store.slot(owner, issue)).apply {
            editor.load("Acme")
            held = files.toSet()
            keep()
        }

    private fun newIssue(owner: ReplicaKey, vararg files: String) = NewIssueForm(
        scope, sent, store.slot(owner, NEW_ISSUE_BOX),
        NewIssueOpening(NewIssueDraft("dock"), null, "ada", Replica.EMPTY, Replica.EMPTY, preview = NO_SERVER),
    ).apply {
        title = "Acme banner"
        files.forEach { pending += PendingFile(it, inline = false) }
        keep()
    }

    @Test
    fun `the files drafts hold are named by workspace`() {
        comment(ACME, "ACME-1", "a_1", "a_2")
        newIssue(ACME, "a_3")
        newIssue(HOME, "a_4")

        assertEquals(mapOf("w_acme" to setOf("a_1", "a_2", "a_3"), "w_home" to setOf("a_4")), store.onlyDraftFiles(emptyMap()))
    }

    @Test
    fun `a file something else has, or may have, is not the draft's to delete`() {
        comment(ACME, "ACME-1", "a_1", "a_2")
        comment(ACME, "ACME-2", "a_3").sending()
        newIssue(ACME, "a_4", "a_5")
        newIssue(HOME, "a_6").sending(Replica.EMPTY, Replica.EMPTY)
        val attached = listOf(file("a_1", "ACME-1"), file("a_2", "ACME-1", comment = "c1"), file("a_4", "ACME-9"), file("a_5"))
            .associateBy { it.id }

        assertEquals(mapOf("w_acme" to setOf("a_1", "a_5")), store.onlyDraftFiles(attached))
    }

    @Test
    fun `a discarded draft's files count until its Undo is over`() {
        val form = newIssue(ACME, "a_1")
        val offer = DiscardOffer(ACME, form.discard()!!, store.slot(ACME, NEW_ISSUE_BOX), { null }) {}

        assertEquals(mapOf("w_acme" to setOf("a_1")), store.onlyDraftFiles(emptyMap()))
        offer.end()
        assertEquals(emptyMap<String, Set<String>>(), store.onlyDraftFiles(emptyMap()))
    }
}
