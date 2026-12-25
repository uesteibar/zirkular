package com.uesteibar.zirkular.replica

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The log can deliver a write's event before the write's own answer arrives. Until then the replica holds the
 * real event and the local copy of it, so here the local one is left out: each real event retires at most one
 * local one. Matches web/src/replica/covered.ts.
 */

/** The overlays left when [gone] leaves after the server accepted it, with [own] as the seqs it answered. */
internal fun retire(overlays: List<Overlay>, gone: Overlay, own: Set<Long> = gone.own): List<Overlay> {
    val rest = overlays.filterNot { it.id == gone.id }
    return if (own.isEmpty()) rest else rest.map { it.copy(taken = it.taken + own) }
}

/** What stood for a local event already: the seq, and the field for an update. */
private typealias Used = MutableSet<Pair<Long, String?>>

/** A delete, a restore and a reorder leave no line in the history of an issue. */
private fun inHistory(e: LogEvent) = removalOf(e.kind) == null && e.kind != Kind.ISSUE_RANKED

/** The local events of each overlay the screen still has to add to [base]. */
internal fun uncovered(base: Replica, overlays: List<Overlay>): List<List<LogEvent>> {
    val answered = overlays.flatMapTo(mutableSetOf()) { it.own }
    val used: Used = mutableSetOf()
    return overlays.map { o ->
        val since = o.since ?: return@map o.events
        fun mayBeOwn(seq: Long) = if (o.own.isNotEmpty()) seq in o.own else seq !in answered && seq !in o.taken
        o.events.mapNotNull { local ->
            // A new issue's key is a guess until the server gives it one, so it may be logged under another.
            val logged = when {
                local.kind == Kind.ISSUE_CREATED -> base.history.values.flatten()
                inHistory(local) -> base.history[local.issueKey].orEmpty()
                else -> o.seen
            }
            val real = logged.filter {
                it.seq != LOCAL_SEQ && it.seq > since && it.kind == local.kind && it.actor == local.actor && mayBeOwn(it.seq)
            }
            left(local, real, used)
        }
    }
}

/** Adds a local event to the screen. An epic that is gone has no lane, so a card on its way there shows without one. */
internal fun applyLocal(r: Replica, local: LogEvent): Replica {
    val epic = (local.fields["epic"] as? JsonObject)?.takeIf { local.kind == Kind.ISSUE_UPDATED }
    val to = epic?.text(TO)
    if (to == null || to in r.epics) return applyEvent(r, local)
    return applyEvent(r, local.copy(payload = JsonObject(local.fields + ("epic" to JsonObject(epic + (TO to JsonNull))))))
}

/** What of [local] no event in [real] stands for: nothing, itself, or the fields of an update still missing. */
private fun left(local: LogEvent, real: List<LogEvent>, used: Used): LogEvent? {
    val a = local.payload as? JsonObject ?: JsonObject(emptyMap())
    if (local.kind != Kind.ISSUE_UPDATED) {
        val match = real.firstOrNull { (it.seq to null) !in used && same(local, it) } ?: return local
        used.add(match.seq to null)
        return null
    }
    // `due_at` is worked out from the other due fields, by each side on its own.
    val fields = a.keys - DUE_AT
    val missing = fields.filter { field ->
        val mine = a[field] as? JsonObject
        val match = real.firstOrNull { e ->
            val change = e.fields[field] as? JsonObject
            (e.seq to field) !in used && change != null && wrote(mine, change)
        }
        if (match != null) used.add(match.seq to field)
        match == null
    }
    return when {
        missing.size == fields.size -> local
        missing.isEmpty() -> null
        else -> local.copy(payload = JsonObject(a.filterKeys { it == DUE_AT || it in missing }))
    }
}

/** Whether the change [real] made is the one [mine] asks for: the same value, or the labels it adds and removes. */
private fun wrote(mine: JsonObject?, real: JsonObject): Boolean {
    val add = mine?.texts("add")
    val remove = mine?.texts("remove")
    if (add == null && remove == null) return canonical(mine?.get("to")) == canonical(real["to"])
    val from = real.texts("from").orEmpty()
    val to = real.texts("to").orEmpty()
    return add.orEmpty().all { to.hasLabel(it) && !from.hasLabel(it) } &&
        remove.orEmpty().all { from.hasLabel(it) && !to.hasLabel(it) }
}

/** As the server stores a value: text trimmed, and a list by what it holds. */
internal fun canonical(v: JsonElement?): String = when (v) {
    null, JsonNull -> "null"
    is JsonArray -> v.map { canonical(it) }.distinct().sorted().toString()
    is JsonPrimitive -> if (v.isString) JsonPrimitive(v.content.trim()).toString() else v.content
    is JsonObject -> v.toString()
}

/** `relates` reads both ways, and the server writes the direction it holds. */
internal fun sameLinkedPair(a: JsonObject, b: JsonObject): Boolean {
    fun ends(p: JsonObject) = canonical(JsonArray(listOfNotNull(p["from"], p["to"])))
    return canonical(a["kind"]) == canonical(b["kind"]) && ends(a) == ends(b)
}

/** Whether two events of one kind and actor say the same. Ids and mentions are the server's own. */
private fun same(local: LogEvent, real: LogEvent): Boolean {
    val a = local.fields
    val b = real.fields
    fun equal(vararg fields: String) = fields.all { canonical(a[it]) == canonical(b[it]) }
    fun list(p: JsonObject, field: String) = canonical(p[field] ?: JsonArray(emptyList()))
    return when (local.kind) {
        Kind.ISSUE_CREATED -> equal("project_id", "title")
        Kind.COMMENT_CREATED -> equal("body", "reply_to") && list(a, "attachments") == list(b, "attachments")
        Kind.ISSUE_LINKED, Kind.ISSUE_UNLINKED -> sameLinkedPair(a, b)
        else -> shareSubject(local, real)
    }
}

/** A due moment, as `issue.updated` carries it beside the due fields it comes from. */
internal const val DUE_AT = "due_at"
