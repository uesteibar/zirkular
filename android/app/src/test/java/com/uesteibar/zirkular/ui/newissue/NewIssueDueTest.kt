package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.ui.duewords.DueField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/* web/src/shell/newIssueDue.test.ts, ported one to one, with what a kept draft opens with. */

private val SUNDAY = LocalDateTime.parse("2026-12-27T14:00")
private val NONE = freshDue(null)
private fun day(day: String, time: String? = null) = Due(day, time)

private fun shown(choice: DueChoice, title: String = "", description: String = "", now: LocalDateTime = SUNDAY, repeats: Boolean = false) =
    dueNow(choice, NewIssueText(title, description), now, repeats)

/** What a person sees: the date that is set, the field its words are in, and the date offered. */
private data class Seen(val due: Due?, val from: DueField? = null, val offer: Due? = null)

private fun seen(choice: DueChoice, title: String = "", description: String = "", now: LocalDateTime = SUNDAY, repeats: Boolean = false): Seen {
    val shown = shown(choice, title, description, now, repeats)
    return Seen(shown.due, shown.set?.field, shown.offer?.words?.let { Due(it.day, it.time) })
}

private fun accepted(description: String, choice: DueChoice = NONE) =
    accept(choice, shown(choice, description = description).offer!!, NewIssueText("", description))

class NewIssueDueTest {
    @Test
    fun `it is filled by the title, and only offered from the description`() {
        assertEquals(Seen(day("2027-01-01", "15:00"), DueField.Title), seen(NONE, title = "Send it friday at 3pm"))
        assertEquals(Seen(null, offer = day("2027-01-01")), seen(NONE, description = "Send it by friday"))
    }

    @Test
    fun `the title's wins when both have one, and the last one written in a field`() {
        assertEquals(Seen(day("2027-01-01"), DueField.Title), seen(NONE, "Send it friday", "By Jan 15"))
        assertEquals(day("2027-01-01"), seen(NONE, title = "Draft tomorrow, send it by friday").due)
    }

    @Test
    fun `it comes from the description once accepted, and the title still wins`() {
        val said = "Send it by friday"
        val taken = accepted(said)
        assertEquals(Seen(day("2027-01-01"), DueField.Description), seen(taken, description = said))
        assertEquals(Seen(day("2026-12-28"), DueField.Title), seen(taken, "Send it tomorrow", said))
        assertEquals(Seen(day("2027-01-01"), DueField.Description), seen(refuse(taken, "tomorrow"), "Send it tomorrow", said))
    }

    @Test
    fun `refused words are not filled or offered again, in either field, but others are`() {
        val refused = refuse(NONE, "By  Friday")
        assertEquals(Seen(null), seen(refused, title = "Send it by friday"))
        assertNull(seen(refused, description = "Send it by friday").offer)
        assertEquals(day("2026-12-28"), seen(refused, title = "Send it by monday").due)
    }

    @Test
    fun `it is the one picked by hand whatever is written, no due date included`() {
        for (due in listOf(day("2027-03-09", "10:00"), null)) {
            assertEquals(Seen(due), seen(pick(NONE, due), "Send it friday", "By Jan 15"))
        }
    }

    @Test
    fun `the day the sheet opened with holds until the title says one, and again once that is undone`() {
        val daily = freshDue(day("2026-12-30"))
        assertEquals(Seen(day("2026-12-30")), seen(daily, title = "Send it"))
        assertEquals(day("2027-01-01"), seen(daily, title = "Send it friday").due)
        assertEquals(day("2026-12-30"), seen(refuse(daily, "friday"), title = "Send it friday").due)
        assertEquals(Seen(day("2026-12-30"), offer = day("2027-01-15")), seen(daily, description = "By Jan 15"))
    }

    @Test
    fun `no words are read while it repeats`() {
        assertEquals(DueNow(null, null, null), shown(NONE, "Send it friday", "By Jan 15", repeats = true))
    }

    @Test
    fun `it follows the day it is read on`() {
        assertEquals(day("2026-12-29"), seen(NONE, title = "Send it tomorrow", now = LocalDateTime.parse("2026-12-28T00:00")).due)
    }

    private val before = "Send it by Jan 1"
    private fun after(text: String) = seen(dueEdited(accepted(before), before, text, SUNDAY), description = text)

    @Test
    fun `an accepted date follows its own words`() {
        assertEquals(Seen(day("2027-01-15"), DueField.Description), after("Send it by Jan 15"))
        assertEquals(Seen(day("2027-01-01"), DueField.Description), after("Please send it by Jan 1"))
    }

    @Test
    fun `an accepted date stays when another is written after it`() {
        assertEquals(Seen(day("2027-01-01"), DueField.Description), after("Send it by Jan 1. The rest by Jan 20"))
    }

    @Test
    fun `an accepted date goes when its words go, and what is written then is only offered`() {
        assertEquals(Seen(null), after("Send it"))
        val gone = dueEdited(accepted(before), before, "Send it", SUNDAY)
        assertEquals(Seen(null, offer = day("2027-01-01")), seen(gone, description = before))
    }

    private fun sent(choice: DueChoice, title: String, repeats: Boolean = false) =
        sentTitle(title, shown(choice, title = title, repeats = repeats))

    @Test
    fun `the title is sent without the words that set the date`() {
        assertEquals("Send the invoice", sent(NONE, " Send the invoice friday "))
        assertEquals("Friday", sent(NONE, "Friday"))
    }

    @Test
    fun `the title keeps words that set nothing - refused, beside a date picked by hand, or under a repeat`() {
        val title = "Send the invoice friday"
        assertEquals(title, sent(refuse(NONE, "friday"), title))
        assertEquals(title, sent(pick(NONE, null), title))
        assertEquals(title, sent(NONE, title, repeats = true))
    }

    @Test
    fun `the title keeps them too when the date came from the description`() {
        val taken = accepted("By Jan 15")
        assertEquals("Fix it for good", sentTitle("Fix it for good", shown(taken, "Fix it for good", "By Jan 15")))
    }

    @Test
    fun `a draft of an older version has only its date, which counts as picked by hand`() {
        val kept = keptDue(day("2027-03-09"), null)
        assertEquals(Seen(day("2027-03-09")), seen(kept, title = "Send it friday"))
    }

    @Test
    fun `a draft of an older version with no date is read`() {
        assertEquals(day("2027-01-01"), seen(keptDue(null, null), title = "Send it friday").due)
    }

    @Test
    fun `a kept draft opens with what was done about its date`() {
        val refused = refuse(NONE, "friday")
        assertEquals(refused, keptDue(day("2027-01-01"), refused))
    }

    @Test
    fun `the day a kept draft is opened for takes the place of another, picked or accepted`() {
        val picked = pick(refuse(NONE, "monday"), day("2027-03-09", "10:00"))
        assertEquals(refuse(freshDue(day("2027-01-02")), "monday"), keptDue(picked.own, picked, "2027-01-02"))
        val taken = accepted("By Jan 15")
        assertEquals(freshDue(day("2027-01-02")), keptDue(day("2027-01-15"), taken, "2027-01-02"))
        // The title's words still take the place of that day.
        assertEquals(day("2027-01-01"), seen(keptDue(null, taken, "2027-01-02"), title = "Send it friday").due)
    }

    @Test
    fun `a kept draft opened for the day it has keeps its time`() {
        val picked = pick(NONE, day("2027-01-02", "10:00"))
        assertEquals(picked, keptDue(picked.own, picked, "2027-01-02"))
    }
}
