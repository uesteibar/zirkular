package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.RecurrenceTemplate
import com.uesteibar.zirkular.replica.SetTo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/* The recurrence routes of ZIR-172 (docs/briefs/zir-169-recurring-wire.md), as web/src/api.ts types them. */

/** The rule kinds the server stores: English is read into an RRULE, cron stays cron. */
object RuleKind {
    const val RRULE = "rrule"
    const val CRON = "cron"
}

/** Body of `POST /api/recurrences/preview`. */
@Serializable
data class RecurrencePreviewBody(
    val text: String,
    val tz: String? = null,
    @SerialName("starts_at") val startsAt: Long? = null,
)

/** What `POST /api/recurrences/preview` reads of a rule: stored nowhere. `next` holds the next 5 periods (ms). */
@Serializable
data class RecurrencePreview(
    val rule: String,
    @SerialName("rule_kind") val ruleKind: String,
    val sentence: String,
    val tz: String,
    val next: List<Long> = emptyList(),
)

/** A recurrence as REST answers it: the definition plus what the server computes at read time. */
@Serializable
data class RecurrenceRead(
    val id: String,
    @SerialName("project_id") val projectId: String,
    val text: String,
    val rule: String,
    @SerialName("rule_kind") val ruleKind: String,
    val sentence: String,
    val tz: String,
    @SerialName("starts_at") val startsAt: Long,
    val template: RecurrenceTemplate,
    val paused: Boolean = false,
    @SerialName("maker_id") val makerId: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    /** The copy that is not Done or Canceled. */
    @SerialName("open_copy") val openCopy: String? = null,
    /** The earliest period not created yet; in the past while periods are queued; null once the rule has ended. */
    @SerialName("next_at") val nextAt: Long? = null,
    /** Periods due and not created yet. */
    val queued: Int = 0,
    val ended: Boolean = false,
) {
    fun definition(): Recurrence =
        Recurrence(id, projectId, text, rule, ruleKind, sentence, tz, startsAt, template, paused, makerId, createdAt, updatedAt)
}

/** A recurrence write answers the recurrence; the events it wrote may come with it, or only through the log. */
@Serializable
data class RecurrenceWritten(val recurrence: RecurrenceRead, val events: List<LogEvent> = emptyList())

/** A copy as `GET /api/recurrences/{id}` lists it, newest first. */
@Serializable
data class RecurrenceCopy(
    val key: String,
    val title: String,
    val status: String,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("occurrence_at") val occurrenceAt: Long? = null,
)

/** What `GET /api/recurrences/{id}` answers: at most 50 copies. */
@Serializable
data class RecurrenceDetail(val recurrence: RecurrenceRead, val copies: List<RecurrenceCopy> = emptyList())

/** A period not created yet. `day` is its day in the recurrence's zone: the due date its copy will get. */
@Serializable
data class Occurrence(
    @SerialName("recurrence_id") val recurrenceId: String,
    @SerialName("project_id") val projectId: String,
    val at: Long,
    val day: String,
    val title: String,
    @SerialName("assignee_id") val assigneeId: String? = null,
    /** Due already and waiting for the open copy to close. */
    val queued: Boolean = false,
)

/**
 * Body of `POST /api/projects/{id}/recurrences`. `title` is needed unless [fromIssue] lends it: that issue
 * of the project becomes the first copy and lends the template fields left out.
 */
@Serializable
data class NewRecurrence(
    val text: String,
    val tz: String? = null,
    @SerialName("starts_at") val startsAt: Long? = null,
    val title: String? = null,
    val description: String? = null,
    val labels: List<String>? = null,
    @SerialName("assignee_id") val assigneeId: String? = null,
    @SerialName("epic_id") val epicId: String? = null,
    val complexity: String? = null,
    @SerialName("from_issue") val fromIssue: String? = null,
)

/** Body of `PATCH /api/recurrences/{id}`: only what is sent changes; [SetTo] `null` clears a field. */
data class RecurrencePatch(
    val text: String? = null,
    val tz: String? = null,
    val startsAt: Long? = null,
    val title: String? = null,
    val description: String? = null,
    val labels: List<String>? = null,
    val assigneeId: SetTo? = null,
    val epicId: SetTo? = null,
    val complexity: SetTo? = null,
    val paused: Boolean? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        text?.let { put("text", it) }
        tz?.let { put("tz", it) }
        startsAt?.let { put("starts_at", it) }
        title?.let { put("title", it) }
        description?.let { put("description", it) }
        labels?.let { list -> put("labels", JsonArray(list.map(::JsonPrimitive))) }
        assigneeId?.let { put("assignee_id", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        epicId?.let { put("epic_id", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        complexity?.let { put("complexity", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        paused?.let { put("paused", it) }
    }
}

@Serializable
internal data class RecurrencesBody(val recurrences: List<RecurrenceRead> = emptyList())

@Serializable
internal data class OccurrencesBody(val occurrences: List<Occurrence> = emptyList())
