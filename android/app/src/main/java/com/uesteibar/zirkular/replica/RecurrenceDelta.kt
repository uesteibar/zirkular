package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.RecurrencePreview
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The `recurrence.updated` payload for [patch], each field's `from` read off [r] as it shows now; only the
 * fields that change. [preview] is what the Repeat sheet read of a new `text`, so its sentence shows before
 * the server answers. Holds only `id` when nothing changes.
 */
internal fun recurrenceDelta(r: Recurrence, patch: RecurrencePatch, preview: RecurrencePreview? = null): JsonObject {
    val fields = mutableMapOf<String, JsonElement>("id" to JsonPrimitive(r.id))
    fun put(field: String, from: JsonElement, to: JsonElement?) {
        if (to != null && to != from) fields[field] = buildJsonObject { put("from", from); put("to", to) }
    }
    val t = r.template
    put("text", text(r.text), patch.text?.let(::text))
    put("tz", text(r.tz), patch.tz?.let(::text))
    put("starts_at", JsonPrimitive(r.startsAt), patch.startsAt?.let(::JsonPrimitive))
    put("paused", JsonPrimitive(r.paused), patch.paused?.let(::JsonPrimitive))
    put("title", text(t.title), patch.title?.let(::text))
    put("description", text(t.description), patch.description?.let(::text))
    put("labels", texts(t.labels), patch.labels?.let(::texts))
    put("assignee_id", text(t.assigneeId), patch.assigneeId?.let { text(it.value) })
    put("epic_id", text(t.epicId), patch.epicId?.let { text(it.value) })
    put("complexity", text(t.complexity), patch.complexity?.let { text(it.value) })
    if (preview != null && patch.text != null) {
        put("rule", text(r.rule), text(preview.rule))
        put("rule_kind", text(r.ruleKind), text(preview.ruleKind))
        put("sentence", text(r.sentence), text(preview.sentence))
    }
    return JsonObject(fields)
}

/** Every field of [patch] reads as sent in [r]: the confirmed state has the change. */
internal fun RecurrencePatch.shownIn(r: Recurrence?): Boolean {
    if (r == null) return false
    val t = r.template
    return (text == null || text == r.text) &&
        (tz == null || tz == r.tz) &&
        (startsAt == null || startsAt == r.startsAt) &&
        (paused == null || paused == r.paused) &&
        (title == null || title == t.title) &&
        (description == null || description == t.description) &&
        (labels == null || labels == t.labels) &&
        (assigneeId == null || assigneeId.value == t.assigneeId) &&
        (epicId == null || epicId.value == t.epicId) &&
        (complexity == null || complexity.value == t.complexity)
}

private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

private fun texts(values: List<String>): JsonElement = JsonArray(values.map(::JsonPrimitive))
