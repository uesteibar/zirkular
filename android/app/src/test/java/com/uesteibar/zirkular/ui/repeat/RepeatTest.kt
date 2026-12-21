package com.uesteibar.zirkular.ui.repeat

import com.uesteibar.zirkular.api.RuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** The cases of web/src/ui/repeat.test.ts that do not type: the teaching error, forms, presets, the next periods. */
class RepeatTest {
    @Test
    fun `the teaching error splits what went wrong from the examples, each with its form`() {
        assertEquals(
            Teaching(
                headline = "Could not understand \"blursday\" in \"every blursday\".",
                examples = listOf(
                    Example(RuleForm.English, "every weekday at 9"),
                    Example(RuleForm.Cron, "0 9 * * 1-5"),
                    Example(RuleForm.RRule, "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9"),
                ),
            ),
            readTeaching("could not understand \"blursday\" in \"every blursday\". $EXAMPLES"),
        )
    }

    @Test
    fun `a teaching message of one sentence is all headline, its quoted words where they are`() {
        val message = "text \"every minute\" repeats 1 minutes apart: two periods must be at least 15 minutes apart, such as \"every 15 minutes\" or \"*/15 * * * *\""
        assertEquals(Teaching(message.replaceFirstChar { it.uppercase() }, emptyList()), readTeaching(message))
    }

    @Test
    fun `what a rule text is read as`() {
        listOf(
            Triple("every weekday at 9", null, RuleForm.English),
            Triple("0 9 * * 1-5", null, RuleForm.Cron),
            Triple("*/15 9-17 * * mon-fri", null, RuleForm.Cron),
            Triple("FREQ=WEEKLY;BYDAY=MO", null, RuleForm.RRule),
            Triple("RRULE:FREQ=DAILY", RuleKind.RRULE, RuleForm.RRule),
            Triple("every day", RuleKind.RRULE, RuleForm.English),
            Triple("0 9 * * *", RuleKind.CRON, RuleForm.Cron),
        ).forEach { (text, kind, form) -> assertEquals(text, form, formOf(text, kind)) }
    }

    @Test
    fun `the presets of an empty field name today, and fill the field with English the server reads`() {
        assertEquals(
            listOf(
                Preset("Every day", "every day"),
                Preset("Every weekday", "every weekday"),
                Preset("Every week on Monday", "every monday"),
                Preset("Every month on the 21st", "every month on the 21st"),
                Preset("Every year on 21 December", "every year on 21 december"),
            ),
            repeatPresets(LocalDate.of(2026, 12, 21)),
        )
    }

    @Test
    fun `each day of the month has its English ordinal`() {
        mapOf(1 to "1st", 2 to "2nd", 3 to "3rd", 11 to "11th", 12 to "12th", 13 to "13th", 22 to "22nd", 31 to "31st").forEach { (day, ordinal) ->
            assertEquals("every month on the $ordinal", repeatPresets(LocalDate.of(2026, 1, day))[3].text)
        }
    }

    @Test
    fun `the next periods read in the rule's zone`() {
        val at = ZonedDateTime.of(2026, 12, 22, 8, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(listOf(NextRow(at, "Tue", "22 Dec", "09:00")), nextRows(listOf(at), "Europe/Madrid"))
        assertEquals(NextRow(at, "Tue", "22 Dec", "03:00"), nextRows(listOf(at), "America/New_York").single())
        assertEquals("2026-12-22", dayIn(at, "Europe/Madrid"))
        assertEquals("2026-12-21", dayIn(ZonedDateTime.of(2026, 12, 22, 2, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), "America/New_York"))
    }

    @Test
    fun `a zone is found by any part of its name, spaces for underscores`() {
        assertEquals(listOf("America/New_York"), zonesMatching("new york"))
        assertTrue("Europe/Madrid" in zonesMatching("madrid"))
        assertTrue("UTC" in zonesMatching(""))
        assertFalse(zonesMatching("").any { it.startsWith("SystemV/") || it.startsWith("Etc/") })
        assertEquals(zonesMatching("").sorted(), zonesMatching(""))
    }

    @Test
    fun `Set waits for a rule the server read`() {
        val read = PreviewState(text = "every day", preview = PREVIEW)
        assertTrue(canSet(read))
        assertFalse(canSet(read.copy(reading = true)))
        assertFalse(canSet(read.copy(text = "  ")))
        assertFalse(canSet(read.copy(preview = null)))
        assertFalse(canSet(read.copy(problem = Teaching("Bad", emptyList()))))
    }

    @Test
    fun `the first copy is due on its period's day in the rule's zone`() {
        val lateMonday = ZonedDateTime.of(2026, 12, 21, 23, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals("2026-12-22", firstDay(PREVIEW.copy(next = listOf(lateMonday), tz = "Europe/Madrid")))
        assertEquals("2026-12-21", firstDay(PREVIEW.copy(next = listOf(lateMonday), tz = "UTC")))
        assertEquals(null, firstDay(PREVIEW.copy(next = emptyList())))
    }

    @Test
    fun `an issue's Repeat sets the recurrence that made it, or makes the issue its first copy, and nothing once that recurrence is gone`() {
        val recurrences = mapOf("rec1" to com.uesteibar.zirkular.replica.newRecurrence("rec1"))
        val plain = com.uesteibar.zirkular.replica.newIssue("ZIR-1")
        assertEquals(RepeatTarget.OfIssue("ZIR-1"), repeatOf(plain, recurrences))
        assertEquals(RepeatTarget.OfRecurrence("rec1", copy = "ZIR-2"), repeatOf(plain.copy(key = "ZIR-2", recurrenceId = "rec1"), recurrences))
        assertEquals(null, repeatOf(plain.copy(key = "ZIR-3", recurrenceId = "rec_gone"), recurrences))
    }

    companion object {
        const val EXAMPLES =
            "Write it in English, such as \"every weekday at 9\"; as cron, such as \"0 9 * * 1-5\"; or as an RRULE, such as \"FREQ=WEEKLY;BYDAY=MO;BYHOUR=9\"."
        val PREVIEW = com.uesteibar.zirkular.api.RecurrencePreview("FREQ=DAILY", RuleKind.RRULE, "Every day", "Europe/Madrid", listOf(1, 2, 3, 4, 5))
    }
}
