package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.newRecurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecurringEditTest {
    private val rec = newRecurrence("r1", "p1").copy(
        template = RecurrenceTemplate(title = "Water the plants", labels = listOf("home"), assigneeId = "m1", complexity = "s"),
    )

    @Test
    fun `a picker on the recurring page edits the template every later copy starts from`() {
        val draft = rec.asDraft()
        assertEquals(RecurrencePatch(assigneeId = SetTo(null)), templatePatch(rec.template, draft.copy(assignee = null)))
        assertEquals(RecurrencePatch(epicId = SetTo("e1")), templatePatch(rec.template, draft.copy(epic = "e1")))
        assertEquals(RecurrencePatch(complexity = SetTo("l")), templatePatch(rec.template, draft.copy(complexity = "l")))
        assertEquals(RecurrencePatch(labels = listOf("home", "garden")), templatePatch(rec.template, draft.withLabelToggled("garden")))
    }

    @Test
    fun `picking what is already set sends nothing`() {
        assertNull(templatePatch(rec.template, rec.asDraft()))
    }
}
