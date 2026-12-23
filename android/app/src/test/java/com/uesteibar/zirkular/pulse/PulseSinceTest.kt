package com.uesteibar.zirkular.pulse

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val DAY_MS = 24 * 60 * 60_000L

class PulseSinceTest {
    private val zone = ZoneId.of("Europe/Madrid")

    /** Shared with the web's `pulse.test.ts`: both are held to the same cases. */
    private val shared = Json.parseToJsonElement(File("../parity/pulse-since.json").readText()).jsonObject

    private fun cases(name: String) = shared.getValue(name).jsonArray.map { it.jsonObject }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun wall(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun JsonObject.moment(key: String): Long = wall(text(key))

    @Test fun `a picked moment is said as the headline says it`() {
        for (c in cases("words")) assertEquals(c.text("name"), c.text("words"), sinceWords(c.moment("at"), c.moment("now"), zone))
    }

    @Test fun `the picker starts where the period does`() {
        for (c in cases("starts")) assertEquals(c.text("name"), c.moment("start"), sinceStart(c.moment("from"), c.moment("now"), zone))
    }

    @Test fun `another day keeps the time, and today stops at now`() {
        for (c in cases("onDay")) {
            assertEquals(c.text("name"), c.moment("gives"), onDay(c.moment("at"), LocalDate.parse(c.text("day")), c.moment("now"), zone))
        }
    }

    private val now = wall("2026-12-23T10:12")

    @Test fun `it can be on any of the last seven days`() {
        val days = sinceDays(now, zone)
        assertEquals(7, days.size)
        assertEquals(LocalDate.parse("2026-12-17") to LocalDate.parse("2026-12-23"), days.first() to days.last())
    }

    @Test fun `a moment is still picked until just before the 30 days the server takes`() {
        for (at in listOf(now - 5 * DAY_MS, now - 29 * DAY_MS)) assertEquals(at, pickedMoment("$at", now))
        for (period in listOf("${now - 30 * DAY_MS + 60_000}", "${now - 31 * DAY_MS}", "7d")) assertNull(period, pickedMoment(period, now))
    }

    @Test fun `it is asked for while it is picked, and the last 24 hours once it is too old`() {
        for (data in listOf(PulseKnown(emptySet(), setOf("m1")), PulseKnown(emptySet(), emptySet()))) {
            val recent = now - DAY_MS
            assertEquals("$recent", pulseQuery(PulsePicks("$recent"), data, "UTC", now).since)
            assertEquals("24h", pulseQuery(PulsePicks("${now - 31 * DAY_MS}"), data, "UTC", now).since)
        }
    }
}
