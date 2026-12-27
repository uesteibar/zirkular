package com.uesteibar.zirkular.ui.duewords

import java.io.File
import java.time.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/* web/src/ui/dueWords/repeatWords.test.ts, ported one to one. */

private const val LONG_LINE = "Some ordinary words of a description that go on. "
private const val LONG_LINES = 1000
private const val LONG_MS = 500L
private val SUNDAY = LocalDateTime.parse("2026-12-27T14:00")

class RepeatWordsTest {
    /** Shared with the web's reader: both are held to the same cases. */
    private val cases = Json.parseToJsonElement(File("../parity/repeat-words.json").readText())
        .jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    private data class Read(val rule: String, val words: String, val saved: String?)

    @Test
    fun `each shared case reads as the web reads it`() {
        assertTrue(cases.isNotEmpty())
        val wrong = cases.mapNotNull { case ->
            fun text(key: String) = case[key]?.jsonPrimitive?.contentOrNull
            val said = text("text")!!
            val field = DueField.entries.first { it.name.lowercase() == text("field") }
            val now = LocalDateTime.parse(text("now"))
            val found = repeatWordsIn(said, field, now).lastOrNull()
            val read = found?.let {
                Read(it.rule, said.substring(it.from, it.to), if (field == DueField.Title) titleWithout(said, it) else null)
            }
            val expected = text("rule")?.let { Read(it, text("words")!!, text("saved")) }
            val dates = if (expected == null) emptyList() else dueWordsIn(said, field, now)
            "${text("field")} \"$said\" at ${text("now")}: expected $expected, read $read, dates $dates".takeIf { read != expected || dates.isNotEmpty() }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `no date is read from a line whose repeat cannot be read whole`() {
        assertEquals(emptyList<DueWords>(), dueWordsIn("Call Ane every day until friday or so", DueField.Title, SUNDAY))
    }

    @Test(timeout = 10_000)
    fun `a repeat is found in a long description without a wait`() {
        val text = LONG_LINE.repeat(LONG_LINES) + "Water it every friday"
        val from = System.nanoTime()
        val found = repeatWordsIn(text, DueField.Description, SUNDAY)
        assertEquals(1, found.size)
        assertTrue((System.nanoTime() - from) / 1_000_000 < LONG_MS)
    }
}
