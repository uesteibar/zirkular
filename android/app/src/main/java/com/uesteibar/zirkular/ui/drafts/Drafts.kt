package com.uesteibar.zirkular.ui.drafts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import com.uesteibar.zirkular.replica.referencedFileIds
import com.uesteibar.zirkular.replica.withoutFiles
import com.uesteibar.zirkular.replica.CONNECTING_WRITE_REASON
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.PickedFile
import com.uesteibar.zirkular.ui.inbox.AnswerField
import com.uesteibar.zirkular.ui.issue.ReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Saved instance state goes through a binder transaction of about 1 MB: a longer text is not put in it. */
const val MAX_SAVED_CHARS = 100_000

/** How many sends are remembered, so that state saved before one of them does not bring its text back. */
private const val SENT_KEPT = 50
private const val ID_SEPARATOR = "\n"

internal val draftJson = Json { ignoreUnknownKeys = true }

/** The drafts that went out, on disk: the saved state of a stopped app is not written again when a send ends. */
class SentDrafts(private val read: () -> String, private val write: (String) -> Unit) {
    /** Oldest first: a string set in the preferences has no order, so the oldest could not be told. */
    private fun ids() = read().split(ID_SEPARATOR).filter { it.isNotEmpty() }

    fun add(id: String) = write((ids().takeLast(SENT_KEPT - 1) + id).joinToString(ID_SEPARATOR))

    operator fun contains(id: String): Boolean = id in ids()
}

internal fun newDraftId(): String = UUID.randomUUID().toString()

/** The key a write went out with, and what it then said: a repeat of the same is answered with the first (law 40). */
@Serializable
data class SentAs(val key: String, val of: List<String>)

/** The same content as the send before keeps its key; anything else is another write. */
internal fun sendAs(was: SentAs?, of: List<String>): SentAs = was?.takeIf { it.of == of } ?: SentAs(newDraftId(), of)

/** A comment being written or on its way: what is written to disk. */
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
    /** Those of [held] that the paperclip put on the comment: they go with it though the text does not name them. */
    val attached: List<String> = emptyList(),
    /** What it went out as; on a draft, what a send that did not go went out as. */
    val send: SentAs? = null,
) {
    /** The files that go with it: the attached ones, and the pictures its text still shows. */
    val owned: List<String>
        get() {
            val named = referencedFileIds(text)
            return held.filter { it in named || it in attached }
        }

    internal fun sendAs(): SentAs = sendAs(send, listOf(text.trim(), reply?.commentId.orEmpty()) + owned.sorted())
}

/** A file the paperclip took that has not arrived yet, for the [field] of an answer or for a comment. */
class AttachingFile internal constructor(val field: AnswerField? = null) {
    /** Null until the file has been read. */
    var name by mutableStateOf<String?>(null)
        internal set
    internal lateinit var job: Job

    fun cancel() = job.cancel()
}

/** Has [file] here for as long as [upload] runs in [scope]: until it ends or is cancelled. */
internal fun MutableList<AttachingFile>.attach(file: AttachingFile, scope: CoroutineScope, upload: suspend () -> Unit) {
    file.job = scope.launch(start = CoroutineStart.LAZY) { upload() }
    add(file)
    file.job.invokeOnCompletion { remove(file) }
    file.job.start()
}

/**
 * The bar as written: the comments on their way, oldest first, the one being written, and the failed sends it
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
class CommentBox(scope: CoroutineScope, private val receipts: SentDrafts, private val slot: DraftSlot) {
    val editor = EditorState("", scope)
    var held by mutableStateOf(emptySet<String>())
    var reply by mutableStateOf<ReplyTarget?>(null)

    /** The ids of the files shown as chips, in the order they arrived. */
    private var attached by mutableStateOf(emptyList<String>())
    val attachedFiles: List<IssueFile> get() = attached.mapNotNull { editor.uploaded[it] }

    val attaching = mutableStateListOf<AttachingFile>()

    /** The server refuses a comment with no text, whatever its files. */
    val canSend: Boolean get() = editor.sentMarkdown.isNotBlank() && !editor.isUploading && attaching.isEmpty()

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

    /** What the failed comment that the bar holds went out as, until the bar is emptied. */
    private var sentAs: SentAs? = null

    val sending: Boolean get() = going.isNotEmpty()
    /** What was taken off the draft since it was last sent. */
    var note by mutableStateOf<String?>(null)
        private set

    /** Pictures the server has no more come off the draft and out of its text. */
    fun takeOff(ids: Set<String>) {
        val mine = held.filter { it in ids }.toSet()
        if (mine.isEmpty()) return
        note = goneNote(mine.map { editor.uploaded[it]?.name ?: it })
        held = held - mine
        attached = attached - mine
        mine.forEach(editor.uploaded::remove)
        editor.load(withoutFiles(editor.markdown, mine))
        keep()
    }

    /** The box is being left: pictures put in and taken out of the text again are given up. Returns them. */
    fun takeLoose(): List<String> {
        val loose = (held - referencedFileIds(editor.markdown) - attached.toSet()).toList()
        if (loose.isEmpty()) return loose
        held = held - loose.toSet()
        loose.forEach(editor.uploaded::remove)
        keep()
        return loose
    }

    /**
     * Puts a file on the comment: [read] gets it from the phone and [send] uploads it, in [scope], so that leaving
     * the page stops it. A refusal goes to [onRefused].
     */
    fun attach(
        scope: CoroutineScope,
        read: suspend () -> PickedFile?,
        send: suspend (PickedFile) -> WriteResult<IssueFile>,
        onRefused: (String) -> Unit,
    ) {
        val file = AttachingFile()
        attaching.attach(file, scope) {
            val picked = read() ?: return@attach
            file.name = picked.name
            when (val result = send(picked)) {
                is WriteResult.Ok -> {
                    editor.uploaded[result.value.id] = result.value
                    held = held + result.value.id
                    attached = attached + result.value.id
                }
                is WriteResult.Refused -> onRefused(result.message)
            }
        }
    }

    /** Takes a chip off the comment. The file is the caller's to delete. */
    fun detach(id: String) {
        attached = attached - id
        held = held - id
        editor.uploaded.remove(id)
        keep()
    }

    init {
        restore(slot.read())
    }

    /** The files of a comment being written or on its way: the issue's list does not show them. */
    val hidden: Set<String> get() = held + going.flatMap { it.held }

    fun snapshot() =
        SavedComment(id, editor.markdown, held.toList(), editor.uploaded.values.toList(), reply, also = carried, attached = attached, send = sentAs)

    /** Takes what the bar holds to send it, and leaves the bar empty. [sent] gets the result back. */
    fun sending(): SavedComment {
        val bar = snapshot().copy(text = editor.sentMarkdown)
        val out = bar.copy(order = ++sends, send = bar.sendAs())
        sentAs = null
        going += out
        back.clear()
        carried = emptyList()
        id = newDraftId()
        editor.load("")
        editor.uploaded.clear()
        held = emptySet()
        attached = emptyList()
        reply = null
        note = null
        keep()
        return out
    }

    /** Writes the draft. Called on every change, so that nothing waits for the box to be left. */
    fun keep() = slot.write(written())

    /** [keep] each time what there is to write changes, for as long as it is called. */
    suspend fun keepWhileChanging() = snapshotFlow(::written).drop(1).collect(slot::write)

    /** What must not be lost; null when there is nothing. */
    private fun written(): String? {
        if (editor.markdown.isBlank() && attached.isEmpty() && reply == null) sentAs = null
        val draft = snapshot()
        val nothing = going.isEmpty() && draft.text.isBlank() && draft.held.isEmpty() && draft.reply == null
        if (nothing) return null
        return draftJson.encodeToString(SavedBar.serializer(), SavedBar(going.toList(), draft, back.toList()))
    }

    /**
     * A send on its way when the app died comes back as a failed one does, unless the server took it.
     * What cannot be read, from an older app, is left out.
     */
    private fun restore(written: String?) {
        val was = written?.let { runCatching { draftJson.decodeFromString(SavedBar.serializer(), it) }.getOrNull() } ?: return
        was.draft.takeIf { it.id !in receipts }?.let {
            id = it.id
            editor.load(it.text)
            it.files.forEach { file -> editor.uploaded[file.id] = file }
            held = it.held.toSet()
            attached = it.attached
            reply = it.reply
            carried = it.also
            sentAs = it.send
        }
        back += was.back.filter { it.id !in receipts }
        sends = (was.going + was.back).maxOfOrNull { it.order } ?: 0
        was.going.filter { it.id !in receipts }.forEach(::takeBack)
    }

    private fun takeExtras(failed: SavedComment) {
        failed.files.forEach { editor.uploaded[it.id] = it }
        held = held + failed.held
        attached = (failed.attached + attached).distinct()
        carried = carried + failed.also + failed.id
        sentAs = sentAs ?: failed.send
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

    /** The send of [comment] ended. A failed one is back in the bar, and on disk, page or no page. */
    fun sent(comment: SavedComment, ok: Boolean) {
        going.remove(comment)
        if (ok) (comment.also + comment.id).forEach(receipts::add) else takeBack(comment)
        keep()
    }
}

/**
 * The drafts that must outlive a page or a workspace. Held by the shell's carry, so a sign-out drops them.
 */
class KeptDrafts {
    /** The New issue sheet on screen, and whose it is. */
    var newIssue: Pair<ReplicaKey, NewIssueForm>? = null
    var discard: DiscardOffer? = null

    fun openNewIssue(owner: ReplicaKey): NewIssueForm? = newIssue?.takeIf { it.first == owner && !it.second.isClosed }?.second

    /** Comment bars with a send on its way, so that a page opened meanwhile shows the same one. */
    val sendingComments = mutableMapOf<Pair<ReplicaKey, String>, CommentBox>()

    /** Answers being written, for each workspace. */
    private val answers = mutableMapOf<ReplicaKey, AnswerDrafts>()

    fun answers(owner: ReplicaKey, store: DraftStore) = answers.getOrPut(owner) { AnswerDrafts(store, owner) }
}

/** What is said of a write that did not go. A refusal gives its reason; a lost line says the app is offline. */
fun notSent(what: String, refused: WriteResult.Refused, kept: String): String {
    return "Could not send $what${why(refused)} $kept"
}

/** The New issue sheet's line: the server's own "no" as it is, and otherwise that the text is still here. */
fun notCreated(what: String, refused: WriteResult.Refused): String =
    if (refused.code.isNotEmpty()) refused.message else "Could not create $what${why(refused)} $TEXT_STILL_HERE"

/**
 * What the New issue sheet says of a create that did not go. Nothing when the server refused it and a file of it
 * turned out to be gone: the note of that says it, and the server's words are for agents.
 */
fun createError(what: String, refused: WriteResult.Refused, fileGone: Boolean): String? =
    if (fileGone && refused.code.isNotEmpty()) null else notCreated(what, refused)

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

/** What is said of files a draft had and the server has no more. */
fun goneNote(names: List<String>): String {
    val (are, they) = if (names.size == 1) "is" to "it was" else "are" to "they were"
    return "${names.joinToString()} $are no longer on the server, so $they taken off. Your text is kept."
}

/**
 * The files that only drafts hold, by workspace id: what a sign-out deletes. [attached] is what the
 * server has of files: one that a comment, or for a New issue any issue, has by now stays. So do those
 * of a comment on its way and of a create whose end was not heard.
 */
fun DraftStore.onlyDraftFiles(attached: Map<String, IssueFile>): Map<String, Set<String>> {
    fun onNoIssue(id: String) = attached[id]?.issueKey.isNullOrEmpty()
    val written = boxes().flatMap { (owner, box, text) ->
        val ids = when {
            // An answer holds no files.
            isAnswerBox(box) -> null
            box == NEW_ISSUE_BOX -> decodedNewIssue(text)?.takeIf { it.creating == null }?.files()?.filter(::onNoIssue)
            else -> {
                val bar = runCatching { draftJson.decodeFromString(SavedBar.serializer(), text) }.getOrNull()
                bar?.let { (it.back + it.draft).flatMap(SavedComment::held).filter { id -> attached[id]?.commentId == null } }
            }
        }
        ids.orEmpty().map { owner to it }
    }
    return (written + offeredFiles().filter { onNoIssue(it.second) })
        .mapNotNull { (owner, id) -> owner.workspaceId?.let { it to id } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.toSet() }
}
