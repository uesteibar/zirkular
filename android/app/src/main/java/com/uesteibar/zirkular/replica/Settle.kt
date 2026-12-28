package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/*
 * When a write the server accepted is over: its local copy goes once the log has brought what it did, and never because
 * time passed (ZIR-293). An answer that names its events is over when the base has them. One that names none is over
 * when its [Delivered] says so. Matches web/src/replica/settle.ts.
 */

/**
 * Whether the log has brought `local`: by what the server `told`, and by what the stream brought since the write was
 * sent (`seen`). `earlier`: the writes before it that are not over.
 */
typealias Delivered = (local: LogEvent, told: Replica, seen: List<LogEvent>, earlier: List<Overlay>) -> Boolean

/** [overlays] without what is over. [seq]: how far the log has come. */
internal fun settle(overlays: List<Overlay>, told: Replica, seq: Long): List<Overlay> {
    val left = overlays.mapIndexed { i, o ->
        val delivered = o.delivered ?: return@mapIndexed o
        val events = o.events.filterNot { delivered(it, told, o.seen, overlays.subList(0, i)) }
        if (events.size == o.events.size) o else o.copy(events = events)
    }
    return left.filter { if (it.confirmedSeq == null) it.delivered != null && it.events.isEmpty() else it.confirmedSeq <= seq }
        .fold(left) { rest, gone -> retire(rest, gone) }
}

/** Gives each write that is out what the stream brought about its things. */
internal fun noteSeen(overlays: List<Overlay>, events: List<LogEvent>): List<Overlay> = overlays.map { o ->
    val since = o.since ?: return@map o
    val about = events.filter { e -> e.seq > since && o.events.any { shareSubject(it, e) } }
    if (about.isEmpty()) o else o.copy(seen = o.seen + about)
}

/** Over when the log brings that [actor] deleted this. What the log says after it may bring the thing back. */
internal fun deletedBy(actor: String, kind: String, id: String): Delivered = { _, _, seen, _ ->
    seen.any { it.kind == kind && it.actor == actor && id in subjectsOf(it) }
}

/** Someone deleted it first: over when the log brings that, or what came after it. */
internal fun alreadyGone(kind: String, id: String): Delivered {
    val removal = removalOf(kind)!!
    return { _, told, seen, _ ->
        !removal.holds(told, id) || seen.any { (it.kind == removal.gone || it.kind == removal.back) && id in subjectsOf(it) }
    }
}

/** The payload fields that have another name in the thing they change. */
private val COLUMN = mapOf("assignee" to "assignee_id", "epic" to "epic_id", "access" to "agent_access")

/** Worked out by each side on its own, or the thing's own name: no change to look for. */
private val NOT_WRITTEN = setOf("id", DUE_AT)

internal fun fieldsOf(issue: Issue): JsonObject = ZkJson.encodeToJsonElement(Issue.serializer(), issue).jsonObject
internal fun fieldsOf(project: Project): JsonObject = ZkJson.encodeToJsonElement(Project.serializer(), project).jsonObject
internal fun fieldsOf(epic: Epic): JsonObject = ZkJson.encodeToJsonElement(Epic.serializer(), epic).jsonObject
internal fun fieldsOf(view: SavedView): JsonObject = ZkJson.encodeToJsonElement(SavedView.serializer(), view).jsonObject
internal fun fieldsOf(member: Member): JsonObject = ZkJson.encodeToJsonElement(Member.serializer(), member).jsonObject

/** The template's fields stand beside the recurrence's own, as an event names them. */
internal fun fieldsOf(recurrence: Recurrence): JsonObject = JsonObject(
    ZkJson.encodeToJsonElement(Recurrence.serializer(), recurrence).jsonObject +
        ZkJson.encodeToJsonElement(RecurrenceTemplate.serializer(), recurrence.template).jsonObject,
)

/** The thing a local event changes, as the log told it, the event kinds that change the same, and which fields they do. */
private class Side(val now: JsonObject?, val kinds: Set<String>, val fields: List<String>? = null)

private fun side(local: LogEvent, told: Replica): Side? {
    val id = subjectsOf(local).firstOrNull().orEmpty()
    fun issue(field: String?, vararg kinds: String) = Side(told.issues[id]?.let(::fieldsOf), setOf(*kinds), field?.let(::listOf))
    return when (local.kind) {
        Kind.ISSUE_UPDATED -> issue(null, local.kind)
        Kind.ISSUE_RANKED -> issue("rank", local.kind)
        Kind.ISSUE_PAUSED, Kind.ISSUE_RESUMED -> issue("paused_by", Kind.ISSUE_PAUSED, Kind.ISSUE_RESUMED)
        Kind.ISSUE_RELEASED -> issue("claim", Kind.ISSUE_RELEASED, Kind.ISSUE_CLAIMED)
        Kind.PROJECT_UPDATED -> Side(told.projects[id]?.let(::fieldsOf), setOf(local.kind))
        Kind.PROJECT_AGENT_ACCESS -> Side(
            told.projects[id]?.let(::fieldsOf),
            setOf(local.kind, Kind.PROJECT_AGENT_INVITED, Kind.PROJECT_AGENT_REMOVED),
            listOf("agent_access", "agents"),
        )
        Kind.EPIC_UPDATED -> Side(told.epics[id]?.let(::fieldsOf), setOf(local.kind))
        Kind.VIEW_UPDATED -> Side(told.views[id]?.let(::fieldsOf), setOf(local.kind))
        Kind.MEMBER_UPDATED -> Side(told.members[id]?.let(::fieldsOf), setOf(local.kind))
        Kind.RECURRENCE_UPDATED -> Side(told.recurrences[id]?.let(::fieldsOf), setOf(local.kind))
        else -> null
    }
}

private fun isEmpty(v: JsonElement?) = when (v) {
    null, JsonNull -> true
    is JsonArray -> v.isEmpty()
    is JsonPrimitive -> v.content.isEmpty() || (!v.isString && (v.content == "false" || v.content == "0"))
    is JsonObject -> false
}

private fun alike(a: JsonElement?, b: JsonElement?) = (isEmpty(a) && isEmpty(b)) || canonical(a) == canonical(b)

/**
 * The server found it all done, so it wrote nothing: someone else did it, and the log may still have to bring that. Over
 * when the log shows what the server answered ([has], the thing as it has it now), or has changed the same again. What
 * was sent is not what to look for: the server trims a text and finds a label in another spelling.
 */
internal fun foundDone(has: JsonObject?): Delivered = { local, told, seen, earlier ->
    val removal = removalOf(local.kind)
    when {
        removal?.back == local.kind -> {
            fun about(e: LogEvent) = shareSubject(local, e)
            seen.any { it.kind == removal.back && about(it) } ||
                // Still there because the delete this takes back has yet to come.
                (subjectsOf(local).all { removal.holds(told, it) } && earlier.none { o -> o.events.any { it.kind == removal.gone && about(it) } })
        }
        isLink(local.kind) -> {
            fun samePair(p: JsonObject) = sameLinkedPair(p, local.fields)
            val linked = told.links.any { samePair(ZkJson.encodeToJsonElement(IssueLink.serializer(), it).jsonObject) }
            linked == (local.kind == Kind.ISSUE_LINKED) || seen.any { isLink(it.kind) && samePair(it.fields) }
        }
        local.kind == Kind.WORKSPACE_MEMBER_REMOVED -> subjectsOf(local).all { told.members[it]?.let { m -> m.revokedAt != null } ?: true }
        else -> {
            val side = side(local, told)
            if (side?.now == null || has == null) true else changed(local, side, side.now, has, seen)
        }
    }
}

private fun changed(local: LogEvent, side: Side, now: JsonObject, has: JsonObject, seen: List<LogEvent>): Boolean {
    val again = seen.filter { it.kind in side.kinds && shareSubject(local, it) }
    if (side.fields != null) return again.isNotEmpty() || side.fields.all { alike(now[it], has[it]) }
    return (local.fields.keys - NOT_WRITTEN).all { field ->
        val column = COLUMN[field] ?: field
        again.any { field in it.fields } || alike(now[column], has[column])
    }
}
