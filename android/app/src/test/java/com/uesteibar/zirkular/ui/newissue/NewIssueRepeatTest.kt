package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/* web/src/shell/newIssueRepeat.test.ts, ported one to one. */

private val SUNDAY = LocalDateTime.parse("2026-12-27T14:00")
private val NONE = freshRepeat()
private fun preview(sentence: String) = RecurrencePreview("FREQ=DAILY", "rrule", sentence, "UTC")
private fun read(rule: String, words: String = rule, field: DueField = DueField.Title) = ReadRule(rule, field, words, preview(rule))
private val PICKED = RepeatDraft("every friday", "Europe/Madrid", preview("Every Friday"))

private fun said(choice: RepeatChoice, title: String = "", description: String = "", held: Boolean = false) =
    repeatNow(choice, NewIssueText(title, description), SUNDAY, held)

/** What the words do: the rule that is set, the field its words are in, and the rule offered. */
private data class SeenRepeat(val set: String? = null, val from: DueField? = null, val offer: String? = null)

private fun seen(choice: RepeatChoice, title: String = "", description: String = "", held: Boolean = false): SeenRepeat {
    val said = said(choice, title, description, held)
    return SeenRepeat(said.set?.words?.rule, said.set?.field, said.offer?.words?.rule)
}

private fun accepted(title: String = "", description: String = "", held: Boolean = false): RepeatChoice =
    accept(NONE, said(NONE, title, description, held).offer!!, NewIssueText(title, description))

class NewIssueRepeatTest {
    @Test
    fun `it is set by the title, and only offered from the description`() {
        assertEquals(SeenRepeat("every day", DueField.Title), seen(NONE, title = "Water every day"))
        assertEquals(SeenRepeat(offer = "every day"), seen(NONE, description = "Water every day"))
    }

    @Test
    fun `the title's wins, and the last one written in a field`() {
        assertEquals(SeenRepeat("every day", DueField.Title), seen(NONE, "Water every day", "Every monday"))
        assertEquals("every monday", seen(NONE, description = "Every day\nevery monday").offer)
    }

    @Test
    fun `it is only offered by the title when held`() {
        assertEquals(SeenRepeat(offer = "every day"), seen(NONE, title = "Water every day", held = true))
    }

    @Test
    fun `it comes from offered words once accepted`() {
        val title = accepted(title = "Water every day", held = true)
        assertEquals(SeenRepeat("every day", DueField.Title), seen(title, title = "Water every day", held = true))
        val described = accepted(description = "Water every day")
        assertEquals(SeenRepeat("every day", DueField.Description), seen(described, description = "Water every day"))
    }

    @Test
    fun `accepted words are followed through an edit, and forgotten when they go`() {
        val taken = accepted(description = "Water every sunday")
        val later = repeatEdited(taken, DueField.Description, "Water every sunday", "Water every sunday at 9am", SUNDAY)
        assertEquals(SeenRepeat("every sunday at 09:00", DueField.Description), seen(later, description = "Water every sunday at 9am"))
        assertNull(repeatEdited(taken, DueField.Description, "Water every sunday", "Water", SUNDAY).accepted)
    }

    @Test
    fun `refused words are not set or offered again, in either field, but others are`() {
        val refused = refuse(NONE, "Every  Sunday")
        assertEquals(SeenRepeat(), seen(refused, title = "Water every sunday"))
        assertEquals(SeenRepeat(), seen(refused, description = "Water every sunday"))
        assertEquals("every monday", seen(refused, title = "Water every monday").set)
    }

    @Test
    fun `it is not read once picked by hand`() {
        assertEquals(SeenRepeat(), seen(pick(NONE, PICKED), "Water every day", "Every monday"))
        assertEquals(SeenRepeat(), seen(pick(NONE, null), "Water every day"))
    }

    private val title = "Water every day"
    private val text = NewIssueText(title, "")

    @Test
    fun `removing a repeat that came from words refuses those words, and leaves others free`() {
        val removed = chooseRepeat(NONE, said(NONE, title).set, null, text)
        assertEquals(SeenRepeat(), seen(removed, title = title))
        assertEquals("every monday", seen(removed, title = "Water every monday").set)
    }

    @Test
    fun `removing a picked one counts as a pick`() {
        val removed = chooseRepeat(pick(NONE, PICKED), null, null, text)
        assertEquals(SeenRepeat(), seen(removed, title = title))
    }

    private fun held(due: DueChoice, attached: Boolean = false) = holdsRepeat(due, attached)

    @Test
    fun `a picked due date, an accepted one and a file hold a repeat back to an offer`() {
        assertEquals(true, held(pick(freshDue(null), Due("2027-01-01"))))
        assertEquals(true, held(freshDue(null).copy(accepted = "by friday")))
        assertEquals(true, held(freshDue(null), attached = true))
        assertEquals("the day Daily opens with", false, held(freshDue(Due("2027-01-01"))))
        assertEquals("No due date", false, held(pick(freshDue(null), null)))
    }

    private fun shown(choice: RepeatChoice, title: String, read: ReadRule?, held: Boolean = false) =
        repeatShown(choice, said(choice, title, held = held), read, NewIssueText(title, ""))

    private fun RepeatNow.words(text: String) = (set ?: offer?.found)?.words?.let { text.substring(it.from, it.to) }

    @Test
    fun `nothing is on screen until the server has read the rule`() {
        assertEquals(RepeatNow(null, null, null), shown(NONE, title, null))
    }

    @Test
    fun `a create sends the rule that was read, and the title without its words`() {
        val now = shown(NONE, title, read("every day"))
        assertEquals(RepeatDraft("every day", null, preview("every day")), now.repeat)
        assertEquals("Water", sentTitle(title, now))
    }

    @Test
    fun `an offered one sends nothing while it is held`() {
        val now = shown(NONE, title, read("every day"), held = true)
        assertNull(now.repeat)
        assertEquals(preview("every day"), now.offer?.preview)
        assertEquals(title, sentTitle(title, now))
    }

    @Test
    fun `the last answer stays on its own words while newer ones are read`() {
        val longer = "Water every sunday at 9am"
        val now = shown(NONE, longer, read("every sunday"))
        assertEquals("every sunday", now.repeat?.text)
        assertEquals("every sunday", now.words(longer))
    }

    @Test
    fun `the last answer moves to the new words when its own are gone`() {
        val other = "Water every monday"
        val now = shown(NONE, other, read("every sunday"))
        assertEquals("every sunday", now.repeat?.text)
        assertEquals("every monday", now.words(other))
    }

    @Test
    fun `the last answer is dropped when its field has no words any more`() {
        assertNull(shown(NONE, "Water", read("every sunday")).repeat)
        assertNull(shown(NONE, title, read("every day", field = DueField.Description)).repeat)
    }

    @Test
    fun `one picked by hand is shown whatever was read`() {
        assertEquals(RepeatNow(PICKED, null, null), shown(pick(NONE, PICKED), title, read("every day")))
    }

    @Test
    fun `a draft of an older version has only its repeat, which counts as picked by hand`() {
        val kept = keptRepeat(NewIssueDraft("dock", repeat = PICKED))
        assertEquals(pick(NONE, PICKED), kept)
        assertEquals(NONE, keptRepeat(NewIssueDraft("dock")))
    }

    @Test
    fun `a kept repeat from words is read again`() {
        val kept = keptRepeat(NewIssueDraft("dock", repeat = PICKED, repeatChoice = NONE))
        assertEquals(SeenRepeat("every day", DueField.Title), seen(kept, title = title))
    }
}
