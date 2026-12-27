package com.uesteibar.zirkular.ui.drafts

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.withoutFiles
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.editor.DuePlace
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.dueTextOf
import com.uesteibar.zirkular.ui.newissue.DueChoice
import com.uesteibar.zirkular.ui.newissue.DueNow
import com.uesteibar.zirkular.ui.newissue.FoundDue
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.NewIssueText
import com.uesteibar.zirkular.ui.newissue.PendingFile
import com.uesteibar.zirkular.ui.newissue.accept
import com.uesteibar.zirkular.ui.newissue.dueNow
import com.uesteibar.zirkular.ui.newissue.edited
import com.uesteibar.zirkular.ui.newissue.freshDue
import com.uesteibar.zirkular.ui.newissue.keptDue
import com.uesteibar.zirkular.ui.newissue.keptPicks
import com.uesteibar.zirkular.ui.newissue.refuse
import com.uesteibar.zirkular.ui.newissue.sentTitle
import com.uesteibar.zirkular.ui.newissue.sortPending
import com.uesteibar.zirkular.ui.shell.IssuePicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import java.time.LocalDateTime
import com.uesteibar.zirkular.ui.newissue.pickDue as picked

/** The one New issue draft of a member in a workspace; a new recurring issue shares it. */
const val NEW_ISSUE_BOX = "new-issue"

private const val PARAGRAPH_GAP = "\n\n"

/** A create that went out and was not heard the end of. [had] are what already had that title in that project. */
@Serializable
data class Creating(val recurring: Boolean, val project: String, val title: String, val had: List<String>)

/** The New issue draft as written. */
@Serializable
data class SavedNewIssue(
    val id: String,
    val draft: NewIssueDraft,
    val title: String,
    val text: String,
    val files: List<IssueFile>,
    val pending: List<PendingFile>,
    val extraLabels: List<String>,
    val creating: Creating? = null,
    /** What its create went out as. */
    val send: SentAs? = null,
    /** The sheet showing it opened with a draft. */
    val old: Boolean = false,
    /** Only in the saved instance state: closing the sheet drops it. */
    val waitingNote: String = "",
    /**
     * Only in the saved instance state of a sheet with nothing changed: a mark of the disk as it was then. The
     * disk lacks what that opening asked for.
     */
    val diskSeen: Int? = null,
) {
    fun files(): List<String> = pending.map { it.id }

    /** A title, a description or a file of its own. Picks alone are no draft. */
    internal val worthKeeping: Boolean get() = title.isNotBlank() || text.isNotBlank() || pending.any { !it.inline }

    /** What the note of a create holds for: a change to any of these makes it another issue. */
    internal fun words() = listOf(title, text, draft.project, files().sorted())

    internal fun encoded(): String = draftJson.encodeToString(serializer(), this)
}

internal fun decodedNewIssue(written: String?): SavedNewIssue? =
    written?.let { runCatching { draftJson.decodeFromString(SavedNewIssue.serializer(), it) }.getOrNull() }

/** What an opening of the sheet knows: what its page asks for, and what the phone has of the server. */
class NewIssueOpening(
    val start: NewIssueDraft,
    /** The day the opening button asks for: it wins over the draft's. */
    val day: String?,
    val me: String,
    /** What screens show: the draft's picks are checked against it. */
    val view: Replica,
    /** What the server has confirmed: an issue still on its way is not in it. */
    val confirmed: Replica,
    /** The agent and project this opening was asked for. */
    val picks: IssuePicks? = null,
    /** The status of the board column it opens from: it wins over the draft's. */
    val status: String? = null,
    /** The phone's clock: the words of a due date are read against it. */
    val now: () -> LocalDateTime = { LocalDateTime.now() },
)

/** The title and the fields a create goes out with: the words that set the date have left the title. */
class Outgoing(val title: String, val draft: NewIssueDraft)

/** An issue the draft turned out to have made already; no [key] for a recurring issue. */
data class Made(val key: String?)

/** The issue [saved] made after all: one of mine that the create's note did not know, or the one holding its file. */
private fun madeBy(saved: SavedNewIssue, confirmed: Replica, me: String): Made? {
    saved.creating?.let { note ->
        if (note.recurring) {
            val made = confirmed.recurrences.values.any {
                it.makerId == me && it.projectId == note.project && it.template.title == note.title && it.id !in note.had
            }
            if (made) return Made(null)
        } else {
            confirmed.issues.values.firstOrNull {
                it.creatorId == me && it.projectId == note.project && it.title == note.title && it.key !in note.had
            }?.let { return Made(it.key) }
        }
    }
    return saved.files().firstNotNullOfOrNull { confirmed.files[it]?.issueKey?.takeIf(String::isNotEmpty) }?.let(::Made)
}

/**
 * [gone] taken back over what was written [since] it was discarded: nothing of either is lost, and [gone]'s
 * picks win. It gets an id of its own, the discarded one being finished.
 */
private fun broughtBack(gone: SavedNewIssue, since: SavedNewIssue?): SavedNewIssue {
    val newer = since?.takeIf { it.worthKeeping } ?: return gone.copy(id = newDraftId(), old = true)
    val title = gone.title.ifBlank { newer.title }
    val text = listOf(
        gone.text,
        newer.title.takeIf { it != title }.orEmpty(),
        newer.text.takeIf { it != gone.text }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(PARAGRAPH_GAP)
    val refused = newer.draft.dueChoice?.refused.orEmpty()
    return gone.copy(
        id = newDraftId(),
        // Words turned down since stay turned down.
        draft = gone.draft.copy(dueChoice = gone.draft.dueChoice?.let { it.copy(refused = (it.refused + refused).distinct()) }),
        title = title,
        text = text,
        files = (gone.files + newer.files).distinctBy { it.id },
        pending = (gone.pending + newer.pending).distinctBy { it.id },
        extraLabels = (gone.extraLabels + newer.extraLabels).distinct(),
        creating = null,
        old = true,
    )
}

/** Undo with no sheet open: [gone] goes back on disk. */
fun bringBack(slot: DraftSlot, gone: SavedNewIssue) =
    slot.write(broughtBack(gone, decodedNewIssue(slot.read())).encoded())

/** What the New issue sheet holds, but for which pickers are open, written to disk as it changes. */
class NewIssueForm(
    scope: CoroutineScope,
    private val receipts: SentDrafts,
    private val slot: DraftSlot,
    private val opening: NewIssueOpening,
) {
    private val fresh = opening.start.copy(dueChoice = freshDue(opening.start.due))
    var draft by mutableStateOf(fresh)
    var title by mutableStateOf("")
    val editor = EditorState("", scope)

    /** The description as a due date is read from it. */
    private val description by derivedStateOf { dueTextOf(editor.doc.blocks) }

    /** The text the accepted words were last looked for in: an edit since then moves them. */
    private var described by mutableStateOf("")
    private var now by mutableStateOf(opening.now())

    /** The due date the sheet shows and Create sends, and the words it comes from or that offer one. */
    val due: DueNow by derivedStateOf {
        dueNow(followed(), NewIssueText(title, description.text), now, draft.repeat != null)
    }
    val pending = mutableStateListOf<PendingFile>()
    val extraLabels = mutableStateListOf<String>()

    /** What was last answered to the Waiting prompt, so that a create the server refused asks with it again. */
    var waitingNote by mutableStateOf("")

    /** It opened with a draft, so there is something to discard. */
    var old by mutableStateOf(false)
        private set
    var isClosed = false
        private set

    /** What was taken off the draft since Create or a discard. */
    var note by mutableStateOf<String?>(null)
        private set

    /** Restored from a state saved before it was created: the sheet has nothing left to do. */
    var alreadyCreated = false
        private set
    /** Which draft the sheet holds: a discard starts another. */
    var id = newDraftId()
        private set
    private var creating: Creating? = null
    private var send: SentAs? = null
    private var notedWords: List<Any>? = null

    /** The create note this sheet found: the issue it names may still arrive. */
    private var found: Creating? = null

    /** What the sheet showed when it opened: until something differs, the disk is left as it is. */
    private var atOpen: List<Any?> = emptyList()
    private var touched = false

    init {
        val was = read()
        if (was != null && (was.id in receipts || madeBy(was, opening.confirmed, opening.me) != null)) {
            finish(was.id)
        } else if (was != null) {
            take(was, keptPicks(opening.view, was.draft, opening.start, opening.day, opening.status).withPicks(opening.view, opening.picks))
            old = true
        }
        atOpen = content()
    }

    private fun read() = decodedNewIssue(slot.read())

    private fun diskMark() = slot.read().hashCode()

    private fun removeOwn(own: String) {
        if (read()?.id == own) slot.write(null)
    }

    private fun finish(own: String) {
        receipts.add(own)
        removeOwn(own)
    }

    private fun take(was: SavedNewIssue, picks: NewIssueDraft = was.draft) {
        id = was.id
        val choice = picks.dueChoice ?: keptDue(picks.due, null)
        draft = picks.copy(due = choice.own, dueChoice = choice)
        title = was.title
        editor.load(was.text)
        described = description.text
        editor.uploaded.clear()
        was.files.forEach { editor.uploaded[it.id] = it }
        pending.clear()
        pending.addAll(was.pending)
        extraLabels.clear()
        extraLabels.addAll(was.extraLabels)
        creating = was.creating
        send = was.send
        found = was.creating
        notedWords = was.words()
    }

    private fun reset() {
        // A picture still going up was for the draft that goes.
        editor.uploads.clear()
        note = null
        take(SavedNewIssue(newDraftId(), fresh, "", "", emptyList(), emptyList(), emptyList()))
        waitingNote = ""
        old = false
        touched = false
        atOpen = content()
    }

    private fun snapshot() = SavedNewIssue(
        id, draft.copy(due = due.due, dueChoice = followed()), title, editor.markdown, editor.uploaded.values.toList(), pending.toList(), extraLabels.toList(),
        creating, send, old,
    )

    /** What a change is judged by. A repeat rule's preview is the server's, read again on each opening. */
    private fun content(): List<Any?> = listOf(
        // The date is worked out of the words and the clock: a day passing is no change of the draft.
        draft.copy(repeat = null, due = null), draft.repeat?.text, draft.repeat?.tz, title, editor.markdown, pending.toList(),
        extraLabels.toList(),
    )

    /** Writes the draft, or takes it away when nothing is left worth keeping. */
    fun keep() {
        if (isClosed || id in receipts) return
        followDue()
        if (!touched && content() == atOpen) return
        touched = true
        val now = snapshot()
        if (creating != null && now.words() != notedWords) creating = null
        if (now.worthKeeping) slot.write(now.copy(creating = creating).encoded()) else removeOwn(id)
    }

    private fun followed(): DueChoice =
        edited(draft.dueChoice ?: freshDue(draft.due), described, description.text, now)

    /** Takes in what an edit of the description did to an accepted date. */
    private fun followDue() {
        val text = description.text
        if (text == described) return
        val choice = followed()
        if (choice != draft.dueChoice) draft = draft.copy(dueChoice = choice)
        described = text
    }

    private fun choose(change: (DueChoice) -> DueChoice) {
        followDue()
        val choice = change(followed())
        draft = draft.copy(due = choice.own, dueChoice = choice)
    }

    /** Where in the description's blocks the words of the date stand, when they are there. */
    internal val descriptionDue: DuePlace?
        get() = (due.set ?: due.offer)?.takeIf { it.field == DueField.Description }
            ?.let { description.placeOf(it.words.from, it.words.to) }

    /** The title a create goes out with. */
    val titleSent: String get() = sentTitle(title, due)

    /** Midnight passed, or the phone's clock or zone changed: the words are read again. */
    fun readAgain() {
        now = opening.now()
    }

    /** A date from the date picker, No due date included. */
    fun pickDue(due: Due?) = choose { picked(it, due) }

    fun acceptDue() {
        val offer = due.offer ?: return
        choose { accept(it, offer.words, description.text) }
    }

    /** Takes back the date that words set. */
    fun undoDue() = refuseWords(due.set)

    /** Turns down the date that words offer. */
    fun refuseDue() = refuseWords(due.offer)

    private fun refuseWords(found: FoundDue?) {
        if (found == null) return
        val words = wordsOf(found)
        choose { refuse(it, words) }
    }

    private fun wordsOf(found: FoundDue) =
        NewIssueText(title, description.text)[found.field].substring(found.words.from, found.words.to)

    /** The words that set the date, as typed. */
    val setWords: String? get() = due.set?.let(::wordsOf)

    fun outgoing(): Outgoing {
        readAgain()
        val read = due
        return Outgoing(titleSent, draft.copy(due = read.due))
    }

    /** [keep] on each change, for as long as it is called. */
    suspend fun keepWhileChanging() = snapshotFlow(::content).collect { keep() }

    /** The saved instance state: what the disk does not have, the picks of a sheet with no draft. */
    fun save(): String? {
        if (title.length + editor.markdown.length > MAX_SAVED_CHARS) return null
        return snapshot().copy(waitingNote = waitingNote, diskSeen = if (touched) null else diskMark()).encoded()
    }

    fun restore(saved: String?) {
        val was = decodedNewIssue(saved) ?: return
        if (was.id in receipts) {
            alreadyCreated = true
            return
        }
        // The disk was written after the state was saved, unless it is still the one an unchanged sheet saw.
        take(read()?.takeIf { it.id == was.id && was.diskSeen != diskMark() } ?: was)
        old = was.old
        waitingNote = was.waitingNote
        atOpen = content()
    }

    /** Create is going out: notes what is there, to know the new one if the answer never comes. */
    fun sending(confirmed: Replica, view: Replica, out: Outgoing = outgoing()): Outgoing {
        val title = out.title
        val project = draft.project
        val recurring = draft.repeat != null
        val had = listOf(confirmed, view).flatMap { r ->
            if (recurring) {
                r.recurrences.values.filter { it.projectId == project && it.template.title == title }.map { it.id }
            } else {
                r.issues.values.filter { it.projectId == project && it.title == title }.map { it.key }
            }
        }.distinct()
        note = null
        creating = Creating(recurring, project, title, had)
        found = null
        touched = true
        val now = snapshot()
        notedWords = now.words()
        slot.write(now.encoded())
        return out
    }

    /** The key a create of [request] goes out with: the one before unless any of it has changed. Labels and files count as sets. */
    fun keyFor(request: NewIssue): String {
        val said = request.copy(labels = request.labels?.sorted(), files = request.files?.sorted())
        return keyOf(ZkJson.encodeToString(NewIssue.serializer(), said))
    }

    fun keyFor(project: String, request: NewRecurrence): String =
        keyOf(project, ZkJson.encodeToString(NewRecurrence.serializer(), request.copy(labels = request.labels?.sorted())))

    /** On disk before the request goes out, so that a killed app sends it again with the same key. */
    private fun keyOf(vararg said: String): String {
        val sent = sendAs(send, said.toList())
        send = sent
        slot.write(snapshot().encoded())
        return sent.key
    }

    /** The create was not made. Only the server's own "no", which has a code, says that for sure. */
    fun refused(code: String) {
        if (code.isEmpty()) return
        creating = null
        read()?.takeIf { it.id == id }?.let { slot.write(it.copy(creating = null).encoded()) }
    }

    /** The server made it: the draft is finished. */
    fun created() = finish(id)

    /** The issue of a create with no answer is there after all, and nothing was changed since: start clean. */
    fun arrived(confirmed: Replica): Made? {
        if (touched || editor.isUploading || found == null || id in receipts) return null
        val made = madeBy(snapshot(), confirmed, opening.me) ?: return null
        finish(id)
        reset()
        return made
    }

    /** Takes the pictures the text no longer shows off the draft, and returns them. */
    private fun takeLoose(): List<String> {
        val loose = sortPending(pending.toList(), editor.markdown).discard
        if (loose.isEmpty()) return loose
        pending.removeAll { it.id in loose }
        loose.forEach(editor.uploaded::remove)
        touched = true
        return loose
    }

    /** The sheet is closing: the draft stays. Returns the pictures to delete. */
    fun close(): List<String> {
        if (isClosed) return emptyList()
        // A created issue's pictures are the create's to delete.
        val loose = if (id in receipts) emptyList() else takeLoose()
        keep()
        isClosed = true
        return loose
    }

    /** Empties the sheet and the disk. Returns what was there, for Undo; null when there was nothing. */
    fun discard(): SavedNewIssue? {
        val gone = snapshot().takeIf { it.worthKeeping && id !in receipts }
        finish(id)
        reset()
        return gone
    }

    /** Undo into the sheet that is open. */
    fun takeBack(gone: SavedNewIssue) {
        take(broughtBack(gone, snapshot()))
        old = true
        touched = true
        keep()
    }

    /** Files the server has no more come off the draft and out of its text. Whether any did. */
    fun takeOff(ids: Set<String>): Boolean {
        val mine = pending.map { it.id }.filter { it in ids }.toSet()
        if (mine.isEmpty()) return false
        note = goneNote(mine.map { editor.uploaded[it]?.name ?: it })
        pending.removeAll { it.id in mine }
        mine.forEach(editor.uploaded::remove)
        editor.load(withoutFiles(editor.markdown, mine))
        touched = true
        keep()
        return true
    }
}

/**
 * The Undo of "Discard draft". The draft is off the disk at once; its files are deleted only when the offer
 * ends without an Undo. [shown] is the New issue sheet open now, which takes the draft back itself. A sign-out
 * ends it with nothing done.
 */
class DiscardOffer(
    val owner: ReplicaKey,
    private val gone: SavedNewIssue,
    private val slot: DraftSlot,
    private val shown: () -> NewIssueForm?,
    private val delete: (List<String>) -> Unit,
) {
    var isOpen = true
        private set

    init {
        // A create whose end was not heard may have made an issue of them: a sign-out leaves those.
        if (gone.creating == null) slot.offer(gone.files())
    }

    private fun take(): Boolean = (isOpen && slot.isLive).also {
        isOpen = false
        if (it) slot.offerOver(gone.files())
    }

    fun undo() {
        if (take()) shown()?.takeBack(gone) ?: bringBack(slot, gone)
    }

    fun end() {
        if (take()) delete(gone.files())
    }
}
