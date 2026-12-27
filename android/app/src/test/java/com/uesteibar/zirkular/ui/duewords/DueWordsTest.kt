package com.uesteibar.zirkular.ui.duewords

import java.io.File
import java.time.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val LONG_LINE = "Some ordinary words of a description that go on. "
private const val LONG_LINES = 1000
private const val LONG_MS = 500L

class DueWordsTest {
    /** Shared with the web's `dueWords.test.ts`: both readers are held to the same cases. */
    private val cases = Json.parseToJsonElement(File("../parity/due-words.json").readText())
        .jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    private data class Read(val day: String, val time: String?, val words: String, val saved: String?)

    @Test
    fun `each shared case reads as the web reads it`() {
        assertTrue(cases.isNotEmpty())
        val wrong = cases.mapNotNull { case ->
            fun text(key: String) = case[key]?.jsonPrimitive?.contentOrNull
            val said = text("text")!!
            val field = DueField.entries.first { it.name.lowercase() == text("field") }
            val found = dueWordsIn(said, field, LocalDateTime.parse(text("now"))).lastOrNull()
            val read = found?.let {
                Read(it.day, it.time, said.substring(it.from, it.to), if (field == DueField.Title) titleWithout(said, it) else null)
            }
            val expected = text("day")?.let { Read(it, text("time"), text("words")!!, text("saved")) }
            "${text("field")} \"$said\" at ${text("now")}: expected $expected, read $read".takeIf { read != expected }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test(timeout = 10_000)
    fun `a long description is read at once`() {
        val text = LONG_LINE.repeat(LONG_LINES) + "Send it by friday"
        val from = System.nanoTime()
        val found = dueWordsIn(text, DueField.Description, LocalDateTime.parse("2026-12-27T14:00"))
        assertEquals(1, found.size)
        assertTrue((System.nanoTime() - from) / 1_000_000 < LONG_MS)
    }
}
