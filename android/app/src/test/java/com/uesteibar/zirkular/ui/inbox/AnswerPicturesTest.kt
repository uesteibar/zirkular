package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.drafts.AnswerDrafts
import com.uesteibar.zirkular.ui.drafts.DraftStore
import com.uesteibar.zirkular.ui.drafts.MapDisk
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.PickedFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val ADA = ReplicaKey("https://zk.test", "ada", "acme")

private fun request(id: String, issue: String, blocks: String, state: String = AgentRequest.PENDING, answer: Answer? = null) = AgentRequest(
    id = id, issueKey = issue, from = "bot", to = "ada", title = id, blocks = Json.parseToJsonElement(blocks).jsonArray,
    state = state, answer = answer, createdAt = 1,
)

private val WHY = request("why", "ACME-1", """[{"type":"free_text","id":"text"}]""")
private val PICK = request("pick", "ACME-2", """[{"type":"choice","id":"db","options":[{"id":"pg","label":"Postgres","recommended":true}]}]""")
private val MAIL = request("mail", "ACME-1", """[{"type":"draft","id":"body","text":"Dear Lin"}]""")

private val TEXT = AnswerField("why", "ACME-1", "text")
private val WORDS = AnswerField("pick", "ACME-2", null)

private fun shown(n: Int) = "![shot $n.png](/api/files/a_$n/shot%20$n.png)"
private fun said(id: String, words: String) =
    request(id, "ACME-2", "[]", AgentRequest.ANSWERED, Answer(words = words, at = 2, by = "ada"))

/** The answers of one person with a disk under them, and a server that takes its time over each upload. */
class AnswerPicturesTest {
    private val disk = MapDisk()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val drafts = AnswerDrafts(DraftStore(disk), ADA)
    private val uploads = mutableListOf<Pair<String, CompletableDeferred<WriteResult<IssueFile>>>>()
    private val removed = mutableListOf<String>()

    /** The files read from the phone, by number. */
    private val read = mutableListOf<Int>()
    private val toasts = mutableListOf<String>()
    private val pictures = AnswerPictures(
        drafts, scope,
        send = { issue, _ -> CompletableDeferred<WriteResult<IssueFile>>().also { uploads += issue to it }.await() },
        remove = { removed += it },
        say = { toasts += it },
    )

    private fun add(field: AnswerField, vararg numbers: Int, type: String = "image/png") {
        drafts.start(listOf(WHY, PICK, MAIL).first { it.id == field.request })
        pictures.add(field, numbers.map { n ->
            {
                read += n
                PickedFile("shot $n.png", type, ByteArray(1))
            }
        })
    }

    /** The server has the upload [n], counted from 1, whose bytes say [type]. */
    private fun arrives(n: Int, type: String = "image/png") = uploads[n - 1].let { (issue, answer) ->
        answer.complete(WriteResult.Ok(IssueFile("a_$n", issue, null, "shot $n.png", 1, type, "sha", "ada", 1), emptyList()))
    }

    /** A field with its editor on screen, wired as the page does. */
    private fun open(field: AnswerField): Pair<EditorState, () -> Unit> {
        fun text(d: DecisionDraft) = if (field.block == null) d.words else (d.values[field.block] as? BlockValue.FreeText)?.text.orEmpty()
        val editor = EditorState(drafts[field.request]?.let(::text).orEmpty(), scope)
        editor.onChange = {
            val written = writtenMarkdown(editor)
            drafts.change(listOf(WHY, PICK, MAIL).first { it.id == field.request }) {
                if (field.block == null) it.copy(words = written) else it.copy(values = it.values + (field.block to BlockValue.FreeText(written)))
            }
        }
        return editor to drafts.shows(field, editor)
    }

    private fun answerTo(r: AgentRequest) = payloadValuesOf(r, drafts[r.id]!!)

    private fun settled(vararg requests: AgentRequest) = Replica.EMPTY.copy(requests = requests.associateBy { it.id }).let {
        ReplicaState(key = ADA, base = it, view = it, connection = ConnectionState.Live, settled = true)
    }

    @Test
    fun `several pictures go up to the issue of their request, and alone they are the answer, in order`() {
        open(TEXT)
        add(TEXT, 1, 2)
        assertTrue(drafts.isUploading("why"))
        assertFalse(drafts.isUploading("pick"))
        assertEquals(LiveSummary("Uploading…", ready = false), liveSummary(WHY, drafts["why"]!!, uploading = true))
        arrives(1)
        assertTrue(drafts.isUploading("why"))
        arrives(2)

        assertFalse(drafts.isUploading("why"))
        assertEquals(listOf("ACME-1", "ACME-1"), uploads.map { it.first })
        assertEquals(emptyList<String>(), blockers(WHY, drafts["why"]!!))
        assertEquals(mapOf("text" to BlockValue.FreeText("${shown(1)}\n\n${shown(2)}")), answerTo(WHY).first)
    }

    @Test
    fun `a HEIC photo goes up for an answer, and shows as the picture the server made of it`() {
        open(TEXT)
        add(TEXT, 1, type = "image/heic")
        arrives(1, type = "image/jpeg")

        assertEquals(emptyList<String>(), toasts)
        assertEquals(mapOf("text" to BlockValue.FreeText(shown(1))), answerTo(WHY).first)
    }

    @Test
    fun `a picture alone as own words replaces the choices, and goes as the note of a decision`() {
        open(WORDS)
        add(WORDS, 1)
        arrives(1)
        assertEquals(emptyMap<String, BlockValue>() to shown(1), answerTo(PICK))

        add(AnswerField("mail", "ACME-1", null), 2)
        arrives(2)
        assertEquals(shown(2), noteOfValues(answerTo(MAIL).first))
        assertEquals("Dear Lin", (answerTo(MAIL).first["body"] as BlockValue.Draft).text)
    }

    @Test
    fun `a page left while a picture goes up finds it in its answer, also after the app was closed`() {
        val (editor, leave) = open(TEXT)
        drafts.start(WHY)
        editor.load("See this")
        editor.onChange("")
        add(TEXT, 1)
        leave()
        // Opened again meanwhile, and written on.
        val (again, _) = open(TEXT)
        arrives(1)

        val text = "See this\n\n${shown(1)}"
        assertEquals("See this", again.markdown)
        assertEquals(mapOf("text" to BlockValue.FreeText(text)), answerTo(WHY).first)
        assertEquals(drafts["why"], AnswerDrafts(DraftStore(disk), ADA)["why"])
        assertNull(drafts["pick"])
    }

    @Test
    fun `any other file is refused before it goes up, or taken off the issue when only the server can tell`() {
        open(TEXT)
        add(TEXT, 7, type = "application/pdf")
        assertEquals(emptyList<String>(), uploads.map { it.first })
        assertEquals(listOf("shot 7.png was not added. An answer takes only pictures and videos the app can show"), toasts)

        add(TEXT, 1)
        arrives(1, type = "text/plain")
        assertEquals(listOf("a_1"), removed)
        assertEquals(2, toasts.size)
        assertEquals(listOf("text"), blockers(WHY, drafts["why"]!!))
        assertFalse(drafts.isUploading("why"))
    }

    @Test
    fun `an upload that fails says so and leaves the text and the next pictures, in order at the caret`() {
        val (editor, _) = open(TEXT)
        editor.load("See this\n\nThanks")
        editor.onChange("")
        editor.focusChanged(editor.doc.blocks.first().id, true)
        add(TEXT, 1, 2, 3)
        uploads[0].second.complete(WriteResult.Refused("You're offline."))
        listOf(2, 3).forEach(::arrives)
        assertEquals(listOf("You're offline."), toasts)
        assertEquals(mapOf("text" to BlockValue.FreeText("See this\n\n${shown(2)}\n\n${shown(3)}\n\nThanks")), answerTo(WHY).first)
    }

    @Test
    fun `a queued picture can be cancelled, and the others are read one at a time and stay in order`() {
        val (editor, _) = open(TEXT)
        add(TEXT, 1, 2, 3)
        assertEquals(listOf(1), read)
        drafts.uploads[1].cancel()
        assertEquals(listOf(1), read)
        assertEquals(listOf("shot 1.png"), editor.uploads.map { it.name })
        arrives(1)
        assertEquals(listOf(1, 3), read)
        assertTrue(drafts.isUploading("why"))
        arrives(2)
        assertEquals(mapOf("text" to BlockValue.FreeText("${shown(1)}\n\n${shown(2)}")), answerTo(WHY).first)
        assertFalse(drafts.isUploading("why"))
    }

    @Test
    fun `a picture can be cancelled on its way up, and the next goes in`() {
        val (editor, _) = open(TEXT)
        add(TEXT, 1, 2)
        drafts.uploads.first().cancel()
        assertEquals(listOf("shot 2.png"), editor.uploads.map { it.name })
        arrives(2)
        assertEquals(mapOf("text" to BlockValue.FreeText(shown(2))), answerTo(WHY).first)
        assertFalse(drafts.isUploading("why"))
        assertEquals(emptyList<String>(), toasts)
    }

    @Test
    fun `a picture that arrives after its request was closed says so, and stays on the issue`() {
        add(TEXT, 1)
        drafts.settle(settled(WHY.copy(state = AgentRequest.WITHDRAWN)))
        arrives(1)
        assertEquals(emptyList<String>(), removed)
        assertEquals(listOf("shot 1.png was not added. The request is closed"), toasts)
        assertNull(drafts["why"])
    }

    @Test
    fun `a sent picture is its name where the answer is a line`() {
        fun line(words: String) = answerSummary(said("pick", words))
        assertEquals("shot 1.png", line(shown(1)))
        assertEquals("Like this:", line("Like **this**:\n\n${shown(1)}"))
        assertEquals("Like this: shot 1.png or not", line("Like this:${shown(1)}or not"))
        assertEquals("Picture", line("![](/api/files/a_1/x.png)"))
    }
}
