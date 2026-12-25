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

/** A comment being written or on its way: what is saved for process death, and what a failed send hands back. */
@Serializable
data class SavedComment(
    val id: String,
    val text: String,
    val held: List<String> = emptyList(),
    val files: List<IssueFile> = emptyList(),
    val reply: ReplyTarget? = null,
    /** The place of a send among those of its box: failed ones come back in this order. */
    val order: Int = 0,
    /** Failed comments that this one holds: sending it sends them too. */
    val also: List<String> = emptyList(),
)

/**
 * The bar as saved: the comments on their way, oldest first, the one being written, and the failed sends it
 * holds, so that one still on its way can be put in its place among them.
 */
@Serializable
private data class SavedBar(
    val going: List<SavedComment>,
    val draft: SavedComment,
    val back: List<SavedComment> = emptyList(),
)

private const val COMMENT_GAP = "\n\n"

private fun joinComments(texts: List<String>) = texts.filter { it.isNotBlank() }.joinToString(COMMENT_GAP)

/** Whether [text] begins with [comment] as a whole comment: words that only contain it are not it. */
private fun startsWith(text: String, comment: String) = text == comment || text.startsWith("$comment$COMMENT_GAP")

/** The comment bar of one issue. It outlives its page's composition, so a send that ends late still reaches it. */
class CommentBox(scope: CoroutineScope, private val receipts: SentDrafts) {
    val editor = EditorState("", scope)
    var held by mutableStateOf(emptySet<String>())
    var reply by mutableStateOf<ReplyTarget?>(null)

    /** Its page is gone for good. */
    var left = false
    private var id = newDraftId()
    private var sends = 0

    /** The comments on their way, oldest first. */
    private val going = mutableStateListOf<SavedComment>()

    /** Failed sends put back in the bar and not sent again, in the order they were sent. */
    private val back = mutableListOf<SavedComment>()

    /** The ids of the failed comments that the bar holds. */
    private var carried = emptyList<String>()

    val sending: Boolean get() = going.isNotEmpty()

    /** The files of a comment being written or on its way: the issue's list does not show them. */
    val hidden: Set<String> get() = held + going.flatMap { it.held }

    fun snapshot() =
        SavedComment(id, editor.markdown, held.toList(), editor.uploaded.values.toList(), reply, also = carried)

    /** Takes what the bar holds to send it, and leaves the bar empty. [sent] gets the result back. */
    fun sending(): SavedComment {
        val out = snapshot().copy(order = ++sends)
        going += out
        back.clear()
        carried = emptyList()
        id = newDraftId()
        editor.load("")
        editor.uploaded.clear()
        held = emptySet()
        reply = null
        return out
    }

    /**
     * What process death must not lose; null when there is nothing. A comment that would take the saved state
     * over its size is left out.
     */
    fun save(): String? {
        var room = MAX_SAVED_CHARS
        fun fits(comment: SavedComment) = (comment.text.length <= room).also { if (it) room -= comment.text.length }
        val onWay = going.filter(::fits)
        val draft = snapshot().takeIf(::fits) ?: SavedComment(id, "")
        val nothing = onWay.isEmpty() && draft.text.isBlank() && draft.held.isEmpty() && draft.reply == null
        if (nothing) return null
        return json.encodeToString(SavedBar.serializer(), SavedBar(onWay, draft, back.filter(::fits)))
    }

    /**
     * A send on its way when the state was saved comes back as a failed one does, unless the server took it.
     * For a box that holds nothing yet.
     */
    fun restore(saved: String?) {
        val was = saved?.let { json.decodeFromString(SavedBar.serializer(), it) } ?: return
        was.draft.takeIf { it.id !in receipts }?.let {
            id = it.id
            editor.load(it.text)
            it.files.forEach { file -> editor.uploaded[file.id] = file }
            held = it.held.toSet()
            reply = it.reply
            carried = it.also
        }
        back += was.back.filter { it.id !in receipts }
        sends = (was.going + was.back).maxOfOrNull { it.order } ?: 0
        was.going.filter { it.id !in receipts }.forEach(::takeBack)
    }

    /**
     * [failed] is what a box held when its last send ended with no page left to show it. The saved state of
     * the page may have brought some of the same sends back: they are told apart by id, not by their words.
     */
    fun putBack(failed: SavedComment) {
        when {
            carried.containsAll(failed.also) && carried.isNotEmpty() -> return
            // It knows every send the box holds, and more: it takes the box's place.
            carried.isNotEmpty() && failed.also.containsAll(carried) -> {
                editor.load(failed.text)
                editor.uploaded.clear()
                held = emptySet()
                reply = failed.reply
            }
            else -> {
                editor.loadBefore(joinComments(listOf(failed.text.trim(), editor.markdown.trim())))
                reply = reply ?: failed.reply
            }
        }
        takeExtras(failed)
    }

    private fun takeExtras(failed: SavedComment) {
        failed.files.forEach { editor.uploaded[it.id] = it }
        held = held + failed.held
        carried = carried + failed.also + failed.id
    }

    /** A failed send goes back after those sent before it, and before everything else. */
    private fun takeBack(failed: SavedComment) {
        var rest = editor.markdown.trim()
        val earlier = mutableListOf<String>()
        for (before in back.filter { it.order < failed.order }) {
            val text = before.text.trim()
            // Edited since it came back: it counts as typed, and stays where it is.
            if (!startsWith(rest, text)) continue
            earlier += text
            rest = rest.removePrefix(text).trim()
        }
        editor.loadBefore(joinComments(earlier + failed.text.trim() + rest))
        takeExtras(failed)
        val later = back.filter { it.order > failed.order }
        if (reply == null || later.any { it.reply == reply }) reply = failed.reply ?: reply
        back.add(back.size - later.size, failed)
    }

    /**
     * The send of [comment] ended. [handOver] gets what the bar holds, once, when the last send has ended with
     * no page left to show a failed one.
     */
    fun sent(comment: SavedComment, ok: Boolean, handOver: (SavedComment) -> Unit) {
        going.remove(comment)
        if (ok) (comment.also + comment.id).forEach(receipts::add) else takeBack(comment)
        if (left && !sending && back.isNotEmpty()) {
            back.clear()
            handOver(snapshot())
        }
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
                also = had.also + comment.also + comment.id,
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
    val note: String = "",
)

/** What the New issue sheet holds, but for which pickers are open. */
class NewIssueForm(scope: CoroutineScope, private val receipts: SentDrafts, start: NewIssueDraft) {
    var draft by mutableStateOf(start)
    var title by mutableStateOf("")
    val editor = EditorState("", scope)
    val pending = mutableStateListOf<PendingFile>()
    val extraLabels = mutableStateListOf<String>()

    /** What was last answered to the Waiting prompt, so that a create the server refused asks with it again. */
    var note by mutableStateOf("")

    /** Restored from a state saved before it was created: the sheet has nothing left to do. */
    var alreadyCreated = false
        private set
    private var id = newDraftId()

    fun save(): String? {
        val text = editor.markdown
        if (title.length + text.length > MAX_SAVED_CHARS) return null
        val saved = SavedNewIssue(id, draft, title, text, editor.uploaded.values.toList(), pending.toList(), extraLabels.toList(), note)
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
        note = was.note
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
