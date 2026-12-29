@file:OptIn(ExperimentalCoroutinesApi::class)

package com.uesteibar.zirkular.ui.inbox

import androidx.compose.ui.text.TextRange
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.drafts.CommentBox
import com.uesteibar.zirkular.ui.drafts.DraftStore
import com.uesteibar.zirkular.ui.drafts.MapDisk
import com.uesteibar.zirkular.ui.drafts.SentDrafts
import com.uesteibar.zirkular.ui.editor.BlockInput
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.LEAD
import com.uesteibar.zirkular.ui.editor.SlashCommand
import com.uesteibar.zirkular.ui.editor.TriggerKind
import com.uesteibar.zirkular.ui.editor.typed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

private fun request(blocks: String) = AgentRequest(
    id = "r1",
    issueKey = "ZIR-1",
    from = "tenex",
    to = "ada",
    title = "Which one?",
    blocks = Json.parseToJsonElement(blocks).jsonArray,
    state = AgentRequest.ANSWERED,
    createdAt = 1_000L,
)

private val FREE_TEXT = request("""[{"type":"free_text","id":"why"}]""")
private val CHOICE = request("""[{"type":"choice","id":"db","options":[{"id":"pg","label":"Postgres"}]}]""")
private val APPROVAL = request("""[{"type":"approval","id":"go"}]""")

private fun answered(r: AgentRequest, values: String? = null, words: String? = null) =
    r.copy(answer = Answer(values = values?.let { Json.parseToJsonElement(it).jsonObject }, words = words, at = 2_000L, by = "ada"))

/** An answer's editor with the caret in its one field, as a tap on the field leaves it. */
private fun answerEditor(scope: TestScope): EditorState = tapped(EditorState("", scope, mentions = false))

private fun tapped(editor: EditorState): EditorState {
    val block = editor.doc.blocks.single()
    editor.field(block)
    editor.focusChanged(block.id, true)
    return editor
}

/** Types [text] at the caret, as a keyboard does, one character at a time: a line break is the Enter key. */
private fun TestScope.type(editor: EditorState, text: String, paste: Boolean = false) {
    for (chunk in if (paste) listOf(text) else text.map(Char::toString)) {
        val block = editor.doc.blocks.first { it.id == editor.focusedId }
        editor.field(block).edit {
            val at = selection
            replace(at.min, at.max, chunk)
            selection = TextRange(at.min + chunk.length)
            with(BlockInput(block.id, block.kind, editor)) { transformInput() }
        }
        editor.fieldChanged(block.id)
        runCurrent()
        settle(editor)
    }
}

/** What the screen does with a focus request: the field asked for takes the caret. */
private fun settle(editor: EditorState) {
    val request = editor.focusRequest ?: return
    val next = editor.doc.typed(request.blockId)!!
    editor.field(next)
    editor.focusedId?.takeIf { it != next.id }?.let { editor.focusChanged(it, false) }
    editor.focusChanged(next.id, true)
    editor.field(next).edit { selection = TextRange(LEAD.length + request.caret) }
    editor.clearFocusRequest(request)
}

/** What reaches the agent when [text] is typed as an answer, and as a comment. */
private fun TestScope.typed(text: String): Pair<String, String> {
    val answer = answerEditor(this).also { type(it, text) }
    val comment = CommentBox(this, SentDrafts({ "" }, {}), DraftStore(MapDisk()).slot(ReplicaKey("https://zk.test", "ada", "acme"), "ZIR-1"))
    type(tapped(comment.editor), text)
    return writtenMarkdown(answer).trim() to comment.sending().text.trim()
}

/** What goes to the server for a free-text request answered with [text]. */
private fun sent(text: String) = toApiAnswerDraft(FREE_TEXT, DecisionDraft(values = mapOf("why" to BlockValue.FreeText(text)))).values

class AnswerMarkdownTest {

    @Test
    fun `plain text typed into an answer reaches the agent as typed`() = runTest {
        val editor = answerEditor(this)
        var typed = ""
        editor.onChange = { typed = writtenMarkdown(editor) }
        type(editor, "a_b * c and 1.5 < 2, see #12 and [x]\nthe file is /srv/a_b/c_d.txt")
        type(editor, "\n    indented, pasted line one\npasted *line* two", paste = true)
        type(editor, "\n    a paragraph that starts indented")
        val expected = "a_b * c and 1.5 < 2, see #12 and [x]\n\nthe file is /srv/a_b/c_d.txt\n    indented, pasted line one\npasted *line* two\n\n    a paragraph that starts indented"
        assertEquals(expected, typed)
        assertEquals(JsonObject(mapOf("why" to JsonObject(mapOf("type" to JsonPrimitive("free_text"), "text" to JsonPrimitive(expected))))), sent(typed))
    }

    @Test
    fun `formatting typed into an answer goes as Markdown`() = runTest {
        val editor = answerEditor(this)
        type(editor, "Use **Postgres** for *now*\n- one\ntwo\n\n`ok`")
        assertEquals("Use **Postgres** for *now*\n\n- one\n- two\n\n`ok`", writtenMarkdown(editor))
    }

    @Test
    fun `what the formatting row and its menu make goes as Markdown, and an at sign is only a letter`() = runTest {
        val made = mapOf(
            SlashCommand.Heading to "## it", SlashCommand.Checklist to "- [ ] it", SlashCommand.CodeBlock to "```\nit\n```",
            SlashCommand.Quote to "> it", SlashCommand.Divider to "---\n\nit",
        )
        SlashCommand.entries.forEach { command ->
            val editor = answerEditor(this)
            type(editor, "/")
            assertEquals(TriggerKind.Slash, editor.trigger?.trigger?.kind)
            editor.slash(command)
            runCurrent()
            settle(editor)
            type(editor, "it")
            assertEquals(made[command], writtenMarkdown(editor))
        }
        val editor = answerEditor(this)
        type(editor, "ask @ad")
        assertNull(editor.trigger)
        assertEquals("ask @ad", writtenMarkdown(editor))
    }

    @Test
    fun `arithmetic, globs, names and files are sent as typed`() = runTest {
        val text = "2 * 3 * 4, *args and **kwargs in __init__.py\nsee README.md and *.ts,*.tsx now"
        val expected = text.replace("\n", "\n\n")
        assertEquals(expected to expected, typed(text))
    }

    @Test
    fun `a table typed by hand is sent as one`() = runTest {
        val table = "| Plan | Price |\n| --- | --- |\n| Pro | 10 |"
        assertEquals(table to table, typed(table))
        val among = "Prices:\n\n$table\n\nThat is all | for now"
        assertEquals(among to among, typed("Prices:\n$table\nThat is all | for now"))
        val bare = "Plan | Price\n:-- | --:\nPro | 10"
        assertEquals(bare to bare, typed(bare))
    }

    @Test
    fun `a table is still pasted as one under a table typed by hand`() = runTest {
        val typed = "| a |\n| - |\n| 1 |"
        val pasted = "| b |\n| - |\n| 2 |"
        val editor = answerEditor(this)
        type(editor, "$typed\n\n")
        type(editor, pasted, paste = true)
        assertEquals(listOf("b", "2"), editor.doc.blocks.firstNotNullOf { it.table }.cells.map { it.text })
        assertEquals("$typed\n\n$pasted", writtenMarkdown(editor))
    }

    @Test
    fun `lines with pipes that make no table, and rows an empty line parts from it, stay apart`() = runTest {
        val lines = "| a | b |\n\n| c | d |"
        assertEquals(lines to lines, typed("| a | b |\n| c | d |"))
        val parted = "| a |\n| - |\n\n| b |"
        assertEquals(parted to parted, typed(parted))
    }

    @Test
    fun `an empty item at the end of a list is not sent`() = runTest {
        assertEquals("- one\n- two" to "- one\n- two", typed("- one\ntwo\n"))
        assertEquals("- [ ] one" to "- [ ] one", typed("- [ ] one\n"))
        assertEquals("> one" to "> one", typed("> one\n"))
        assertEquals("Yes." to "Yes.", typed("Yes.\n- "))
    }

    @Test
    fun `an emptied answer is nothing, not the marker of its list`() = runTest {
        val editor = answerEditor(this)
        type(editor, "- x")
        val block = editor.doc.blocks.single()
        editor.field(block).edit { replace(LEAD.length, length, "") }
        editor.fieldChanged(block.id)
        runCurrent()
        assertNotEquals("", editor.markdown)
        assertEquals("", writtenMarkdown(editor))
    }

    @Test
    fun `a sent answer is plain words where it is a line`() {
        val words = answered(CHOICE, words = "**Neither**: use `duck_db`\n\n- one\n- two")
        assertEquals("Neither: use duck_db\none\ntwo", summarize(words, words.answer!!))
        assertEquals("Neither: use duck_db", answerSummary(words))

        val text = answered(FREE_TEXT, values = """{"why":{"type":"free_text","text":"Use [the docs](https://x.test) *first*"}}""")
        assertEquals("Use the docs first", answerSummary(text))
        assertEquals("Use the docs first", answerLine(FREE_TEXT, DecisionDraft(values = mapOf("why" to BlockValue.FreeText("Use [the docs](https://x.test) *first*")))))

        val note = answered(APPROVAL, values = """{"go":{"type":"approval","approved":true,"note":"Ship it **today**\nthen tell me"}}""")
        assertEquals("Ship it today", answerNote(note))
    }

    @Test
    fun `a sent answer is the words of its table or its code where it is a line`() {
        assertEquals("Plan Price Pro 10", answerSummary(answered(CHOICE, words = "| Plan | Price |\n| --- | --- |\n| Pro | 10 |")))
        assertEquals("# install first npm ci", answerSummary(answered(CHOICE, words = "```\n# install first\nnpm ci\n```")))
        val words = answered(CHOICE, words = "First\nsecond\n\n- one\n  - **two**\n- [ ] three\n\n> four\n> five\n\n---\n\n- &nbsp;")
        assertEquals("First\nsecond\none\ntwo\nthree\nfour\nfive", summarize(words, words.answer!!))
    }

    @Test
    fun `an answer written before it was Markdown keeps its words in its line`() {
        val old = answered(FREE_TEXT, values = """{"why":{"type":"free_text","text":"First a_b * c\nthen #12 at 1.5 < 2"}}""")
        assertEquals("First a_b * c\nthen #12 at 1.5 < 2", summarize(old, old.answer!!))
    }
}
