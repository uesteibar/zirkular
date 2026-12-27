package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.duewords.dueWordsIn
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

private val SUNDAY = LocalDateTime.parse("2026-12-27T14:00")

class DueTextTest {
    /** The Markdown under each date's words, as the block holds it: what gets the colour and takes the tap. */
    private fun underlined(markdown: String): List<String> {
        val blocks = EditorDoc.parse(markdown).blocks
        val text = dueTextOf(blocks)
        val all = blocks.flatMap { it.table?.cells ?: listOf(it) }
        return dueWordsIn(text.text, DueField.Description, SUNDAY).map { words ->
            val at = text.placeOf(words.from, words.to)
            all.first { it.id == at.block }.text.substring(at.from, at.to)
        }
    }

    @Test
    fun `words after bold and italic text are found where they stand`() {
        assertEquals(listOf("by friday"), underlined("**Report** and *notes* by friday"))
    }

    @Test
    fun `words inside marks or cut by them keep the marks between them`() {
        assertEquals(listOf("by friday"), underlined("Send it **by friday**"))
        assertEquals(listOf("by** friday"), underlined("Send it **by** friday"))
    }

    @Test
    fun `words after a mention, a project or an issue key are found where they stand`() {
        assertEquals(listOf("by friday"), underlined("Ask @{m_1} about ZIR-4 by friday"))
    }

    @Test
    fun `words after an emoji are found where they stand, in UTF-16 units`() {
        assertEquals(listOf("by friday"), underlined("\uD83C\uDF89\uD83D\uDC4D Party by friday"))
    }

    @Test
    fun `code, links and quotes are not read`() {
        for (markdown in listOf(
            "Run `by friday`",
            "See [by friday](https://example.com/friday)",
            "See https://example.com/by-friday",
            "> Send it by friday",
            "```\nSend it by friday\n```",
            "![by friday](/api/files/a_1f/shot.png)",
        )) {
            assertEquals(markdown, emptyList<String>(), underlined(markdown))
        }
    }

    @Test
    fun `each block and each table cell is a line of its own`() {
        assertEquals(listOf("by friday", "by monday"), underlined("Intro\n\n- [ ] by friday\n\n| Who | When |\n| --- | --- |\n| Ana | by monday |"))
        assertEquals("a date does not run from one block into the next", emptyList<String>(), underlined("- Send it by\n- friday the report is read"))
    }
}
