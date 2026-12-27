package com.uesteibar.zirkular.ui.drafts

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.ui.newissue.DueChoice
import com.uesteibar.zirkular.ui.newissue.freshRepeat
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import com.uesteibar.zirkular.ui.newissue.PendingFile
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import com.uesteibar.zirkular.ui.shell.IssuePicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

private val OWNER = ReplicaKey("https://zk.test", "ada", "acme")
private val SHOT = IssueFile("a_1f", "", null, "shot.png", 3, "image/png", "sha", "ada", 1)
private const val SHOT_TEXT = "See ![shot.png](/api/files/a_1f/shot.png)"
private const val TITLE = "Acme banner"

private fun project(id: String) = Project(id = id, key = id.uppercase(), name = id, nextNumber = 1, createdAt = 1)

private val REPLICA = Replica.EMPTY.copy(
    members = listOf(newMember("ada", HUMAN), newMember("lin", HUMAN)).associateBy { it.id },
    projects = listOf(project("dock"), project("zed")).associateBy { it.id },
    epics = mapOf("e1" to Epic("e1", "dock", "Launch", createdAt = 1)),
)

private fun issue(key: String, title: String = TITLE, project: String = "dock", creator: String = "ada") =
    Issue(key = key, projectId = project, number = 1, title = title, status = "todo", creatorId = creator, createdAt = 1, updatedAt = 1, rank = "a")

private fun recurrence(id: String, title: String = TITLE, maker: String = "ada") = Recurrence(
    id = id, projectId = "dock", text = "daily", rule = "FREQ=DAILY", ruleKind = "rrule", sentence = "Every day",
    tz = "UTC", startsAt = 1, template = RecurrenceTemplate(title), makerId = maker, createdAt = 1, updatedAt = 1,
)

private fun having(vararg issues: Issue) = REPLICA.copy(issues = issues.associateBy { it.key })

class NewIssueDraftsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val disk = MapDisk()
    private var receipts = ""
    private val sent = SentDrafts({ receipts }, { receipts = it })

    private fun slot() = DraftStore(disk).slot(OWNER, NEW_ISSUE_BOX)

    /** A sheet opening over one disk, from a page of "zed". */
    private fun open(confirmed: Replica = REPLICA, view: Replica = REPLICA, day: String? = null) =
        NewIssueForm(scope, sent, slot(), NewIssueOpening(NewIssueDraft("zed", due = day?.let(::Due)), day, "ada", view, confirmed, preview = NO_SERVER))

    /** A sheet opening from the board column of [status]. */
    private fun openFromColumn(status: String) =
        NewIssueForm(scope, sent, slot(), NewIssueOpening(NewIssueDraft("zed", status = status), null, "ada", REPLICA, REPLICA, status = status, preview = NO_SERVER))

    private val picks = NewIssueDraft(
        project = "dock", epic = "e1", status = "in_progress", assignee = "lin", due = Due("2026-03-01", "09:00"),
        dueChoice = DueChoice(own = Due("2026-03-01", "09:00")),
        repeatChoice = freshRepeat(),
        complexity = "high", labels = listOf("web"),
    )

    private fun typed() = open().apply {
        draft = picks
        title = TITLE
        editor.load(SHOT_TEXT)
        editor.uploaded[SHOT.id] = SHOT
        pending += PendingFile(SHOT.id, inline = true)
        extraLabels += "web"
        keep()
    }

    @Test
    fun `what was typed and picked is there when the sheet opens again, with its files`() {
        assertEquals(false, typed().old)
        val again = open()
        assertEquals(picks, again.draft)
        assertEquals(TITLE, again.title)
        assertEquals(SHOT_TEXT, again.editor.markdown)
        assertEquals(listOf(PendingFile(SHOT.id, inline = true)), again.pending.toList())
        assertEquals(SHOT, again.editor.uploaded[SHOT.id])
        assertEquals(listOf("web"), again.extraLabels.toList())
        assertEquals(true, again.old)
    }

    @Test
    fun `only a title, a description or a file makes a draft`() {
        val form = open()
        form.draft = picks
        form.keep()
        assertEquals(emptyMap<String, String>(), disk.entries)
        form.title = TITLE
        form.keep()
        assertEquals(1, disk.entries.size)
        form.title = "  "
        form.keep()
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `the button's day wins, and only a change writes it`() {
        typed()
        val before = disk.entries.toMap()
        val again = open(day = "2026-04-02")
        assertEquals(Due("2026-04-02"), again.draft.due)
        again.keep()
        assertEquals(before, disk.entries)
        again.title = "Acme poster"
        again.keep()
        assertEquals(Due("2026-04-02"), open().draft.due)
    }

    @Test
    fun `the board column wins over the draft's status, and an opening with no column keeps it`() {
        typed()
        assertEquals(picks.copy(status = "backlog"), openFromColumn("backlog").draft)
        assertEquals(picks, open().draft)
    }

    @Test
    fun `an untouched sheet keeps the column's status through process death, and a changed one its own`() {
        typed()
        val untouched = openFromColumn("backlog")
        untouched.keep()
        val saved = untouched.save()
        assertEquals("backlog", openFromColumn("backlog").apply { restore(saved) }.draft.status)

        val changed = openFromColumn("backlog")
        val before = changed.save()
        changed.draft = changed.draft.copy(status = "waiting")
        changed.keep()
        assertEquals("waiting", openFromColumn("backlog").apply { restore(before) }.draft.status)
    }

    @Test
    fun `an opening for an agent in a project wins over the draft's picks, whose words stay`() {
        typed()
        val before = disk.entries.toMap()
        val asked = IssuePicks(assignee = "ada", project = "zed")
        val again = NewIssueForm(
            scope, sent, slot(),
            NewIssueOpening(NewIssueDraft("zed", assignee = "ada"), null, "ada", REPLICA, REPLICA, asked, preview = NO_SERVER),
        )
        assertEquals(picks.copy(project = "zed", epic = null, assignee = "ada"), again.draft)
        assertEquals(TITLE, again.title)
        assertEquals(SHOT_TEXT, again.editor.markdown)
        again.keep()
        assertEquals("looking at it writes nothing", before, disk.entries)
    }

    @Test
    fun `the draft keeps its project, and what is gone since is not picked`() {
        typed()
        assertEquals("the same day keeps its time", picks.due, open(day = "2026-03-01").draft.due)

        val noEpic = open(view = REPLICA.copy(epics = emptyMap())).draft
        assertEquals(picks.copy(epic = null), noEpic)
        val noMember = open(view = REPLICA.copy(members = REPLICA.members - "lin")).draft
        assertEquals(picks.copy(assignee = null), noMember)
        val noProject = open(view = REPLICA.copy(projects = REPLICA.projects - "dock")).draft
        assertEquals(picks.copy(project = "zed", epic = null), noProject)
        assertEquals("a replica not read yet says nothing", picks, open(view = Replica.EMPTY).draft)
    }

    @Test
    fun `a created issue is never offered again, nor written by a sheet that still shows it`() {
        val first = typed()
        first.sending(REPLICA, REPLICA)
        val meanwhile = open()
        first.created()
        meanwhile.title = "typed late"
        meanwhile.keep()
        assertEquals(emptyMap<String, String>(), disk.entries)
        assertEquals("", open().title)
    }

    @Test
    fun `a create with no answer is finished once the issue of mine is there`() {
        typed().sending(having(issue("DOCK-1")), REPLICA)
        val notIt = listOf(
            "the one that was there" to having(issue("DOCK-1")),
            "someone else's" to having(issue("DOCK-2", creator = "lin")),
            "another title" to having(issue("DOCK-2", title = "Acme poster")),
            "another project" to having(issue("ZED-2", project = "zed")),
        )
        notIt.forEach { (case, confirmed) -> assertEquals(case, TITLE, open(confirmed).title) }
        val empty = open(having(issue("DOCK-1"), issue("DOCK-2")))
        assertEquals("", empty.title)
        assertEquals(false, empty.old)
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun `a recurring issue is told apart from an issue with its title`() {
        val form = typed()
        form.pickRepeat(RepeatDraft("daily", "UTC", RecurrencePreview("FREQ=DAILY", "rrule", "Every day", "UTC", listOf(1L))))
        form.sending(REPLICA, REPLICA)
        assertEquals(TITLE, open(having(issue("DOCK-2"))).title)
        assertEquals("", open(REPLICA.copy(recurrences = mapOf("r1" to recurrence("r1")))).title)
    }

    @Test
    fun `a draft whose file an issue has by now was created`() {
        typed()
        val attached = REPLICA.copy(files = mapOf(SHOT.id to SHOT.copy(issueKey = "DOCK-2")))
        assertEquals("", open(attached).title)
    }

    @Test
    fun `a create refused over a file that is gone says nothing of its own`() {
        val refused = WriteResult.Refused("file a_1 is not one of your uploads", code = "invalid")
        assertEquals(null, createError("the issue", refused, fileGone = true))
        assertEquals("file a_1 is not one of your uploads", createError("the issue", refused, fileGone = false))
        val unanswered = WriteResult.Refused("timeout")
        assertEquals(notCreated("the issue", unanswered), createError("the issue", unanswered, fileGone = true))
    }

    @Test
    fun `the note of a create holds only while title, description, project and files are unchanged`() {
        val changes = listOf<Pair<String, NewIssueForm.() -> Unit>>(
            "title" to { title = "Acme poster" },
            "description" to { editor.load("Other words") },
            "project" to { draft = draft.copy(project = "zed", epic = null) },
            "files" to { pending.clear() },
        )
        changes.forEach { (case, change) ->
            disk.entries.clear()
            typed().sending(REPLICA, REPLICA)
            val form = open()
            form.change()
            form.title = form.title.ifBlank { TITLE }
            form.keep()
            val kept = form.title
            val arrived = having(issue("DOCK-2", title = kept, project = form.draft.project))
            assertEquals(case, kept, open(arrived).title)
        }
        disk.entries.clear()
        typed().sending(REPLICA, REPLICA)
        open().apply { draft = draft.copy(status = "todo") }.keep()
        assertEquals("", open(having(issue("DOCK-2"))).title)
    }

    @Test
    fun `a create the server refused leaves no note, one with no answer does`() {
        val refused = typed()
        refused.sending(REPLICA, REPLICA)
        refused.close()
        refused.refused("validation")
        assertEquals(TITLE, open(having(issue("DOCK-2"))).title)

        val lost = open()
        lost.sending(REPLICA, REPLICA)
        lost.refused("")
        assertEquals("", open(having(issue("DOCK-2"))).title)
    }

    @Test
    fun `an issue that arrives while the sheet is untouched empties it`() {
        typed().sending(REPLICA, REPLICA)
        val untouched = open()
        assertNull(untouched.arrived(REPLICA))
        assertEquals(Made("DOCK-2"), untouched.arrived(having(issue("DOCK-2"))))
        assertEquals("", untouched.title)
        assertEquals("zed", untouched.draft.project)
        assertEquals(emptyMap<String, String>(), disk.entries)

        typed().sending(REPLICA, REPLICA)
        val typing = open()
        typing.draft = typing.draft.copy(status = "todo")
        typing.keep()
        assertNull(typing.arrived(having(issue("DOCK-2"))))
        assertEquals(TITLE, typing.title)
    }

    @Test
    fun `closing deletes only the pictures the text no longer shows`() {
        val form = typed()
        form.editor.uploaded["a_2e"] = SHOT.copy(id = "a_2e")
        form.pending += PendingFile("a_2e", inline = true)
        form.keep()
        assertEquals(listOf("a_2e"), form.close())
        assertEquals(listOf(SHOT.id), open().pending.map { it.id })
        assertEquals(emptyList<String>(), form.close())
    }

    @Test
    fun `closing while a create is on its way deletes none of its files, however often`() {
        val attached = PendingFile("a_2f", inline = false)
        val form = typed().apply {
            editor.uploaded[attached.id] = IssueFile(attached.id, "", null, "plan.pdf", 3, "application/pdf", "sha", "ada", 1)
            pending += attached
        }
        form.sending(REPLICA, REPLICA)
        assertEquals(emptyList<String>(), form.close())
        val again = open()
        assertEquals(listOf(SHOT.id, attached.id), again.pending.map { it.id })
        assertEquals(emptyList<String>(), again.close())
    }

    @Test
    fun `discard empties the sheet and the disk, and Undo brings it all back`() {
        typed()
        val form = open()
        val gone = form.discard()!!
        assertEquals("", form.title)
        assertEquals("", form.editor.markdown)
        assertEquals("zed", form.draft.project)
        assertEquals(false, form.old)
        assertEquals(emptyMap<String, String>(), disk.entries)
        assertEquals(listOf(SHOT.id), gone.files())

        form.takeBack(gone)
        assertEquals(TITLE, form.title)
        assertEquals(picks, form.draft)
        assertEquals(true, form.old)
        assertEquals(TITLE, open().title)
    }

    @Test
    fun `Undo keeps what was written since, after what comes back`() {
        val gone = typed().discard()!!
        open().apply {
            title = "Acme poster"
            editor.load("Newer words")
            extraLabels += "print"
            keep()
        }
        bringBack(slot(), gone)
        val again = open()
        assertEquals(TITLE, again.title)
        assertEquals("$SHOT_TEXT\n\nAcme poster\n\nNewer words", again.editor.markdown)
        assertEquals(listOf("web", "print"), again.extraLabels.toList())
        assertEquals(picks, again.draft)
    }

    @Test
    fun `Undo with no sheet open and nothing written since puts the draft back`() {
        val gone = typed().discard()!!
        bringBack(slot(), gone)
        assertEquals(TITLE, open().title)
    }

    @Test
    fun `there is nothing to take back from an empty sheet`() {
        assertNull(open().discard())
    }

    @Test
    fun `a file the server has no more is taken off, out of the text too, and named`() {
        val form = typed()
        form.editor.load("Before\n\n$SHOT_TEXT after")
        form.takeOff(setOf(SHOT.id, "a_9"))
        assertEquals(goneNote(listOf("shot.png")), form.note)
        assertEquals("Before\n\nSee  after", form.editor.markdown)
        assertEquals(emptyList<PendingFile>(), form.pending.toList())
        assertEquals("Before\n\nSee  after", open().editor.markdown)
    }

    @Test
    fun `the answer to the Waiting prompt outlives a process death, not a closed sheet`() {
        val form = typed()
        form.waitingNote = "the wording, from legal"
        assertEquals("the wording, from legal", open().apply { restore(form.save()) }.waitingNote)
        form.close()
        assertEquals("", open().waitingNote)
    }

    @Test
    fun `a sheet saved for process death takes what the disk has, which was written later`() {
        val form = typed()
        val saved = form.save()
        form.title = "Acme poster"
        form.keep()
        val again = open().apply { restore(saved) }
        assertEquals("Acme poster", again.title)
        assertEquals(false, again.old)

        again.created()
        assertEquals(true, open().apply { restore(saved) }.alreadyCreated)
    }

    private val deleted = mutableListOf<List<String>>()

    private fun offered(form: NewIssueForm, store: DraftStore, shown: () -> NewIssueForm? = { null }) =
        DiscardOffer(OWNER, form.discard()!!, store.slot(OWNER, NEW_ISSUE_BOX), shown) { deleted += it }

    @Test
    fun `Undo restores into the sheet that is open, and then nothing is deleted`() {
        val store = DraftStore(disk)
        typed()
        var later: NewIssueForm? = null
        val offer = offered(open(), store) { later }
        later = open()
        offer.undo()
        offer.end()
        assertEquals(TITLE, later?.title)
        assertEquals(emptyList<List<String>>(), deleted)
        assertEquals(false, offer.isOpen)
    }

    @Test
    fun `an offer that ends without an Undo deletes its files, once, and cannot be undone`() {
        typed()
        val offer = offered(open(), DraftStore(disk))
        offer.end()
        offer.end()
        offer.undo()
        assertEquals(listOf(listOf(SHOT.id)), deleted)
        assertEquals("", open().title)
    }

    @Test
    fun `after sign-out an offer does nothing`() {
        val store = DraftStore(disk)
        typed()
        val offer = offered(open(), store)
        store.clear()
        offer.undo()
        offer.end()
        assertEquals(emptyList<List<String>>(), deleted)
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    /** What Create on [form] sends it with. */
    private fun keyOf(form: NewIssueForm): String {
        form.sending(REPLICA, REPLICA)
        val files = form.pending.map { it.id }
        return form.keyFor(form.draft.toRequest(form.title, form.editor.markdown, files, ZoneOffset.UTC))
    }

    @Test
    fun `a create tried again is sent with the same key, also from a sheet opened again`() {
        val form = typed()
        val first = keyOf(form)
        assertEquals(first, keyOf(form))
        assertEquals(first, keyOf(open()))
    }

    @Test
    fun `a change to anything the create says makes a new key, not the order of its labels`() {
        val form = typed()
        form.draft = picks.copy(labels = listOf("web", "bug"))
        val first = keyOf(form)
        form.draft = picks.copy(labels = listOf("bug", "web"))
        assertEquals(first, keyOf(form))
        form.draft = form.draft.copy(complexity = "low")
        assertNotEquals(first, keyOf(form))
    }

    @Test
    fun `a key is forgotten once the issue is made or the draft discarded`() {
        val made = typed()
        val first = keyOf(made)
        made.created()
        val second = keyOf(typed())
        assertNotEquals(first, second)
        val discarded = open()
        discarded.discard()
        assertNotEquals(second, keyOf(typed()))
    }

    @Test
    fun `a recurring issue keeps its key too`() {
        val form = typed()
        form.pickRepeat(RepeatDraft("daily", "UTC", RecurrencePreview("FREQ=DAILY", "rrule", "Every day", "UTC", listOf(1L))))
        fun key(of: NewIssueForm): String {
            of.sending(REPLICA, REPLICA)
            return of.keyFor(of.draft.project, of.draft.toRecurrence(of.title, of.editor.markdown))
        }
        val first = key(form)
        assertEquals(first, key(open()))
    }

    @Test
    fun `a draft written before creates had keys still opens`() {
        slot().write("""{"id":"d1","draft":{"project":"dock"},"title":"$TITLE","text":"","files":[],"pending":[],"extraLabels":[]}""")
        assertEquals(TITLE, open().title)
    }
}
