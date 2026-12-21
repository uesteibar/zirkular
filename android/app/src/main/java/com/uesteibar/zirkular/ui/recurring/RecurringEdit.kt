package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft

/** The template as the New issue sheet's pickers edit it, so the recurring page reuses them. */
fun Recurrence.asDraft() = NewIssueDraft(
    project = projectId,
    epic = template.epicId,
    assignee = template.assigneeId,
    complexity = template.complexity,
    labels = template.labels,
)

/** What a picker changed in the template [t], as a patch; null when it changed nothing. */
fun templatePatch(t: RecurrenceTemplate, d: NewIssueDraft): RecurrencePatch? {
    val patch = RecurrencePatch(
        labels = d.labels.takeIf { it != t.labels },
        assigneeId = changed(t.assigneeId, d.assignee),
        epicId = changed(t.epicId, d.epic),
        complexity = changed(t.complexity, d.complexity),
    )
    return patch.takeIf { it != RecurrencePatch() }
}

private fun changed(old: String?, new: String?): SetTo? = if (old == new) null else SetTo(new)
