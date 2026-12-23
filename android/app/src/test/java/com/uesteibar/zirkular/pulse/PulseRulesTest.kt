package com.uesteibar.zirkular.pulse

import com.uesteibar.zirkular.api.PulseChoice
import com.uesteibar.zirkular.api.PulsePiece
import com.uesteibar.zirkular.api.PulseQuery
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.api.ZkJson
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cases of the web's `pulse.test.ts`: both apps decide the same. */
class PulseRulesTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun at(day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(2026, 3, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun `a name shows only its member, and everyone again when it was the only one shown`() {
        val cases = mapOf(
            emptyList<String>() to listOf("m1"),
            listOf("m1", "m2") to listOf("m1"),
            listOf("m2") to listOf("m1"),
            listOf("m1") to emptyList(),
        )
        for ((picked, next) in cases) assertEquals("$picked", next, only(picked, "m1"))
    }

    @Test fun `a pick comes and goes, and the others stay in the order they were picked`() {
        assertEquals(listOf("p2", "p1"), toggled(listOf("p2"), "p1"))
        assertEquals(listOf("p2"), toggled(listOf("p2", "p1"), "p1"))
    }

    @Test fun `ids that are gone from the data count for nothing`() {
        assertEquals(listOf("p3", "p1"), known(listOf("p3", "gone", "p1"), setOf("p1", "p2", "p3")))
    }

    @Test fun `picks that cannot be read start from the last 24 hours of everything`() {
        for (kept in listOf(null, "", "{", """{"period":7,"projects":"p1","members":[1]}""")) {
            assertEquals("$kept", PulsePicks(), readPicks(kept))
        }
        val kept = PulsePicks("7d", listOf("p1", "p2"), listOf("m1"))
        assertEquals(kept, readPicks(ZkJson.encodeToString(PulsePicks.serializer(), kept)))
    }

    @Test fun `the request names the picks, and not the ones that are gone`() {
        val data = PulseKnown(projects = setOf("p1", "p2"), members = setOf("m1"))
        val cases = mapOf(
            PulsePicks() to PulseQuery("24h", "UTC"),
            PulsePicks("left", listOf("p1", "gone", "p2"), listOf("gone", "m1")) to PulseQuery("left", "UTC", listOf("p1", "p2"), listOf("m1")),
            PulsePicks(projects = listOf("gone")) to PulseQuery("24h", "UTC"),
        )
        for ((picks, query) in cases) assertEquals("$picks", query, pulseQuery(picks, data, "UTC"))
    }

    @Test fun `every pick is asked for while the data is not here yet`() {
        val picks = PulsePicks(projects = listOf("p1"), members = listOf("m1"))
        assertEquals(PulseQuery("24h", "UTC", listOf("p1"), listOf("m1")), pulseQuery(picks, PulseKnown(emptySet(), emptySet()), "UTC"))
    }

    @Test fun `an open menu keeps every row where it was, with its new count, and adds what is new at the end`() {
        fun choice(id: String, finished: Int = 0) = PulseChoice(id, id, finished)
        assertEquals(
            listOf(choice("a", 4), choice("b", 2), choice("c", 9)),
            menuChoices(listOf(choice("a", 1), choice("b", 2), choice("c", 3)), listOf(choice("c", 9), choice("a", 4))),
        )
        assertEquals(listOf("b", "a"), menuChoices(listOf(choice("b")), listOf(choice("a"), choice("b"))).map { it.id })
    }

    @Test fun `a selector pictures the selected ones, or the first choices, three at most`() {
        val choices = listOf("a", "b", "c", "d").map { PulseChoice(it, it) }
        assertEquals(listOf("a", "b", "c"), pictured(emptyList(), choices))
        assertEquals(listOf("d"), pictured(listOf("d"), choices))
        assertEquals(listOf("d", "c", "b"), pictured(listOf("d", "c", "b", "a"), choices))
    }

    @Test fun `a selector pictures who its words stand for, and goes by the selection when that is not said`() {
        val choices = listOf("a", "b", "c", "d").map { PulseChoice(it, it) }
        assertEquals(listOf("b"), pictured(listOf("a", "b"), choices, listOf("b")))
        assertEquals(listOf("d", "c", "b"), pictured(emptyList(), choices, listOf("d", "c", "b", "a")))
        assertEquals(listOf("d"), pictured(listOf("d"), choices, emptyList()))
    }

    @Test fun `the pieces join into one text that knows which words open something`() {
        val said = spoken(
            listOf(
                PulsePiece("In the "),
                PulsePiece("last 24 hours", slot = PulseSlot.PERIOD),
                PulsePiece(", "),
                PulsePiece("", issues = listOf("WEB-3")),
                PulsePiece("2 issues", issues = listOf("WEB-1", "WEB-2")),
                PulsePiece("."),
            ),
        )
        assertEquals("In the last 24 hours, 2 issues.", said.text)
        assertEquals(listOf("last 24 hours", "2 issues"), said.marks.map { said.text.substring(it.start, it.end) })
        assertEquals(listOf(PulseSlot.PERIOD, null), said.marks.map { it.slot })
        assertEquals(listOf(emptyList(), listOf("WEB-1", "WEB-2")), said.marks.map { it.issues })
    }

    @Test fun `a separator is tied to the words before it, so no line starts with one`() {
        val said = spoken(listOf(PulsePiece("A title", issues = listOf("WEB-1")), PulsePiece(" · "), PulsePiece("one · two")))
        assertEquals("A title\u00a0· one\u00a0· two", said.text)
        assertEquals(listOf("A title"), said.marks.map { said.text.substring(it.start, it.end) })
    }

    @Test fun `a line of its own starts with a capital, but a title stays as it was written`() {
        assertEquals("Issues in review", spoken(listOf(PulsePiece("issues in review")), ownLine = true).text)
        assertEquals("iOS build is late", spoken(listOf(PulsePiece("iOS build", issues = listOf("APP-1")), PulsePiece(" is late")), ownLine = true).text)
    }

    @Test fun `a row says how much is finished`() {
        val cases = mapOf(0 to "Nothing finished", 1 to "1 issue finished", 12 to "12 issues finished")
        for ((n, label) in cases) assertEquals(label, finishedLabel(n))
    }

    @Test fun `a time names its day when it is not from today`() {
        val now = at(18, 16, 0)
        val cases = mapOf(
            at(18, 9, 5) to "09:05",
            at(17, 23, 59) to "Tue 23:59",
            at(12, 8, 0) to "Thu 08:00",
            // A week ago, when the weekday would read as today.
            at(11, 8, 0) to "11 Mar, 08:00",
        )
        for ((moment, label) in cases) assertEquals(label, whenLabel(moment, now, zone))
        assertEquals("Offline · as of Tue 23:59", offlineLabel(at(17, 23, 59), now, zone))
    }

    @Test fun `new events wait for what is left of five seconds after the last request`() {
        assertEquals(0, refreshWait(null, 1_000_000))
        assertEquals(3_000, refreshWait(1_000_000, 1_002_000))
        assertEquals(0, refreshWait(1_000_000, 1_005_000))
    }
}
