package com.uesteibar.zirkular.ui.drafts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.uesteibar.zirkular.replica.CONNECTING_WRITE_REASON
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.issue.ReplyTarget
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.PendingFile
import kotlinx.coroutines.CoroutineScope
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Saved instance state goes through a binder transaction of about 1 MB: a longer text is not put in it. */
const val MAX_SAVED_CHARS = 100_000

/** How many sends are remembered, so that state saved before one of them does not bring its text back. */
private const val SENT_KEPT = 50
private const val ID_SEPARATOR = "\n"

private val json = Json { ignoreUnknownKeys = true }

/** The drafts that went out, on disk: the saved state of a stopped app is not written again when a send ends. */
class SentDrafts(private val read: () -> String, private val write: (String) -> Unit) {
    /** Oldest first: a string set in the preferences has no order, so the oldest could not be told. */
    private fun ids() = read().split(ID_SEPARATOR).filter { it.isNotEmpty() }

    fun add(id: String) = write((ids().takeLast(SENT_KEPT - 1) + id).joinToString(ID_SEPARATOR))

    operator fun contains(id: String): Boolean = id in ids()
}

private fun newDraftId(): String = UUID.randomUUID().toString()

/** A comment being written: what is saved for process death, and what a failed send hands back. */
@Serializable
data class SavedComment(
    val id: String,
    val text: String,
    val held: List<String> = emptyList(),
    val files: List<IssueFile> = emptyList(),
    val reply: ReplyTarget? = null,
)

/** The comment bar of one issue. It outlives its page's composition, so a send that ends late still reaches it. */
class CommentBox(scope: CoroutineScope, private val receipts: SentDrafts) {
    val editor = EditorState("", scope)
    var held by mutableStateOf(emptySet<String>())
    var reply by mutableStateOf<ReplyTarget?>(null)
    var sending by mutableStateOf(false)

    /** Its page is gone for good. */
    var left = false
    private var id = newDraftId()

    /** What was handed to the send on its way. */
    private var out: SavedComment? = null

    fun snapshot() = SavedComment(id, editor.markdown, held.toList(), editor.uploaded.values.toList(), reply)

    fun sending() {
        out = snapshot()
        sending = true
    }

    /** What process death must not lose; null when there is nothing, or too much to put in the saved state. */
    fun save(): String? {
        val now = snapshot()
        val nothing = now.text.isBlank() && now.held.isEmpty() && now.reply == null
        if (nothing || now.text.length > MAX_SAVED_CHARS) return null
        return json.encodeToString(SavedComment.serializer(), now)
    }

    fun restore(saved: String?) {
        val was = saved?.let { json.decodeFromString(SavedComment.serializer(), it) } ?: return
        if (was.id in receipts) return
        id = was.id
        editor.load(was.text)
        was.files.forEach { editor.uploaded[it.id] = it }
        held = was.held.toSet()
        reply = was.reply
    }

    /** A send that failed somewhere else comes back before what the box holds now. */
    fun putBack(failed: SavedComment) {
        val now = editor.markdown.trim()
        val text = failed.text.trim()
        // There already, as a whole comment at the start: words that only contain it are not it.
        val there = now == text || now.startsWith("$text\n\n")
        if (!there) editor.load(listOf(text, now).filter { it.isNotEmpty() }.joinToString("\n\n"))
        failed.files.forEach { editor.uploaded[it.id] = it }
        held = held + failed.held
        reply = reply ?: failed.reply
    }

    /** The send of what the box holds ended. [handOver] gets it when it failed with no page left to show it. */
    fun sent(ok: Boolean, handOver: (SavedComment) -> Unit) {
        val was = out ?: snapshot()
        out = null
        sending = false
        if (!ok) {
            if (left) handOver(snapshot())
            return
        }
        receipts.add(id)
        id = newDraftId()
        // Words added while it went are not sent yet: they stay.
        editor.load(editor.markdown.trim().removePrefix(was.text.trim()).trim())
        editor.uploaded.keys.removeAll(was.held.toSet())
        held = held - was.held.toSet()
        if (reply == was.reply) reply = null
    }
}

/** Comments that failed with their page already left, by workspace and issue. Memory only. */
class UnsentComments {
    private val waiting = mutableStateMapOf<String, SavedComment>()

    fun keep(key: String, comment: SavedComment) {
        val had = waiting[key]
        waiting[key] = if (had == null) {
            comment
        } else {
            had.copy(
                text = listOf(had.text, comment.text).filter { it.isNotBlank() }.joinToString("\n\n"),
                held = had.held + comment.held,
                files = had.files + comment.files,
                reply = had.reply ?: comment.reply,
            )
        }
    }

    fun take(key: String): SavedComment? = waiting.remove(key)

    operator fun contains(key: String): Boolean = key in waiting
}

@Serializable
private data class SavedNewIssue(
    val id: String,
    val draft: NewIssueDraft,
    val title: String,
    val text: String,
    val files: List<IssueFile>,
    val pending: List<PendingFile>,
    val extraLabels: List<String>,
)

/** What the New issue sheet holds, but for which pickers are open. */
class NewIssueForm(scope: CoroutineScope, private val receipts: SentDrafts, start: NewIssueDraft) {
    var draft by mutableStateOf(start)
    var title by mutableStateOf("")
    val editor = EditorState("", scope)
    val pending = mutableStateListOf<PendingFile>()
    val extraLabels = mutableStateListOf<String>()

    /** Restored from a state saved before it was created: the sheet has nothing left to do. */
    var alreadyCreated = false
        private set
    private var id = newDraftId()

    fun save(): String? {
        val text = editor.markdown
        if (title.length + text.length > MAX_SAVED_CHARS) return null
        val saved = SavedNewIssue(id, draft, title, text, editor.uploaded.values.toList(), pending.toList(), extraLabels.toList())
        return json.encodeToString(SavedNewIssue.serializer(), saved)
    }

    fun restore(saved: String?) {
        val was = saved?.let { json.decodeFromString(SavedNewIssue.serializer(), it) } ?: return
        if (was.id in receipts) {
            alreadyCreated = true
            return
        }
        id = was.id
        draft = was.draft
        title = was.title
        editor.load(was.text)
        was.files.forEach { editor.uploaded[it.id] = it }
        pending.clear()
        pending.addAll(was.pending)
        extraLabels.clear()
        extraLabels.addAll(was.extraLabels)
    }

    fun created() = receipts.add(id)
}

/**
 * The drafts that must outlive a page or a workspace. Held by the shell's carry, so a sign-out drops them.
 */
class KeptDrafts {
    val unsentComments = UnsentComments()

    /** Comment bars with a send on its way, so that a page opened meanwhile shows the same one. */
    val sendingComments = mutableMapOf<String, CommentBox>()

    /** Answers being written, one map for each workspace. */
    private val decisions = mutableMapOf<ReplicaKey?, SnapshotStateMap<String, DecisionDraft>>()

    fun decisions(workspace: ReplicaKey?) = decisions.getOrPut(workspace) { mutableStateMapOf() }
}

/** What is said of a write that did not go. A refusal gives its reason; a lost line says the app is offline. */
fun notSent(what: String, refused: WriteResult.Refused, kept: String): String {
    return "Could not send $what${why(refused)} $kept"
}

/** The New issue sheet's line: the server's own "no" as it is, and otherwise that the text is still here. */
fun notCreated(what: String, refused: WriteResult.Refused): String =
    if (refused.code.isNotEmpty()) refused.message else "Could not create $what${why(refused)} $TEXT_STILL_HERE"

/** Ends the first sentence. Only the server's own "no" comes with a code; a lost line is in the transport's words. */
private fun why(refused: WriteResult.Refused): String = when {
    refused.code.isNotEmpty() -> ": " + refused.message.removeSuffix(".") + "."
    refused.message == CONNECTING_WRITE_REASON -> ". $CONNECTING_WRITE_REASON"
    refused.offline -> ". You're offline."
    else -> "."
}

const val TEXT_STILL_HERE = "Your text is still here"
const val TEXT_KEPT = "Your text is kept"
const val ANSWER_STILL_HERE = "Your answer is still here"
const val ANSWER_KEPT = "Your answer is kept"
