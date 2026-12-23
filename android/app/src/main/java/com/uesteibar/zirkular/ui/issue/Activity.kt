package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Mention
import com.uesteibar.zirkular.replica.dueAt
import com.uesteibar.zirkular.replica.zoneOrNull
import com.uesteibar.zirkular.ui.inbox.bundlesOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.ZoneId

/** Saves of the same text field by the same member this close to each other read as one edit. Same rule as the server and the web. */
const val COALESCE_WINDOW_MS = 10 * 60 * 1000L

private val TEXT_FIELDS = setOf("title", "description")

/** The two sides of a changed field in an event. */
private const val FROM = "from"
private const val TO = "to"

enum class FileHow { Added, Removed, Restored }

/** What one line of the Activity tells, as in the web's `activity.ts`. Statuses and complexities stay in their wire form. */
sealed interface Change {
    data object Created : Change

    /** A recurring copy was made: by the schedule, not by whoever set it up. */
    data object CreatedByRecurrence : Change
    data class Status(val from: String, val to: String) : Change
    data class Assign(val to: String?) : Change
    data class Epic(val to: String?) : Change
    data class DueDate(val from: Due?, val to: Due?) : Change
    data class Complexity(val from: String?, val to: String?) : Change
    data class Label(val label: String, val removed: Boolean) : Change
    data class Pr(val url: String, val removed: Boolean) : Change

    /** [to] is the other issue. [incoming]: the link was written from it, and this issue is the one it points at. */
    data class Link(val kind: String, val to: String, val removed: Boolean, val incoming: Boolean) : Change
    data class Title(val from: String) : Change
    data class Description(val from: String, val to: String) : Change
    data object Paused : Change
    data object Resumed : Change
    data class Claimed(val session: String, val label: String?) : Change
    data object Released : Change
    data object Restored : Change

    /** The issue came from another project, where its key was [from]. */
    data class Moved(val from: String) : Change
    data object MoveUndone : Change
    data class Reopened(val requestId: String) : Change
    data class File(val id: String, val name: String, val how: FileHow) : Change
}

sealed interface ActivityItem {
    val ev: LogEvent

    data class Line(override val ev: LogEvent, val change: Change) : ActivityItem
    data class Comment(override val ev: LogEvent, val commentId: String) : ActivityItem
    data class Request(override val ev: LogEvent, val requestId: String) : ActivityItem

    /** Requests asked together, oldest first, at the place of the first one. */
    data class Bundle(override val ev: LogEvent, val requestIds: List<String>) : ActivityItem
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.pair(name: String): JsonObject? = this[name] as? JsonObject

private fun JsonObject.side(name: String, side: String): String? = pair(name)?.text(side)

private fun JsonObject.sideList(name: String, side: String): List<String> =
    ((pair(name)?.get(side)) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> = this?.toList() ?: emptyList()

/**
 * What happened to when the issue is due, in the reader's own day and time. The event tells a time in the zone it was
 * written in, and names only the fields that changed; its moment is what every reader shares.
 */
private fun dueChange(p: JsonObject, zone: ZoneId): Change? {
    val moment = p.pair("due_at")
    if (moment == null) {
        // The same moment, written in another zone: nobody sees a difference.
        if (p.pair("due_date") == null || p.pair("due_tz") != null) return null
        return Change.DueDate(p.side("due_date", FROM)?.let { Due(it) }, p.side("due_date", TO)?.let { Due(it) })
    }
    fun momentOf(side: String): Long? = (moment[side] as? JsonPrimitive)?.longOrNull
    // The time came or went on a day that stayed, which the event leaves out. In a zone this device does not know it is
    // the reader's day, which can be one off.
    fun keptDay(): String? {
        val at = momentOf(FROM) ?: momentOf(TO) ?: return null
        val writtenIn = p.side("due_tz", FROM) ?: p.side("due_tz", TO) ?: return null
        return dueAt(at, zoneOrNull(writtenIn) ?: zone).day
    }
    fun side(which: String): Due? = momentOf(which)?.let { dueAt(it, zone) }
        ?: (if (p.pair("due_date") != null) p.side("due_date", which) else keptDay())?.let { Due(it) }
    return Change.DueDate(side(FROM), side(TO))
}

private fun changesOf(e: LogEvent, zone: ZoneId): List<Change> {
    val p = e.fields
    val out = mutableListOf<Change>()
    p.pair("title")?.let { out += Change.Title(p.side("title", "from").orEmpty()) }
    p.pair("description")?.let { out += Change.Description(p.side("description", "from").orEmpty(), p.side("description", "to").orEmpty()) }
    p.pair("status")?.let { out += Change.Status(p.side("status", "from").orEmpty(), p.side("status", "to").orEmpty()) }
    p.pair("assignee")?.let { out += Change.Assign(p.side("assignee", "to")) }
    p.pair("epic")?.let { out += Change.Epic(p.side("epic", "to")) }
    dueChange(p, zone)?.let { out += it }
    p.pair("complexity")?.let { out += Change.Complexity(p.side("complexity", "from"), p.side("complexity", "to")) }
    p.pair("labels")?.let {
        val from = p.sideList("labels", "from")
        val to = p.sideList("labels", "to")
        to.filter { it !in from }.forEach { out += Change.Label(it, removed = false) }
        from.filter { it !in to }.forEach { out += Change.Label(it, removed = true) }
    }
    p.pair("pull_requests")?.let {
        val from = p.sideList("pull_requests", "from")
        val to = p.sideList("pull_requests", "to")
        to.filter { it !in from }.forEach { out += Change.Pr(it, removed = false) }
        from.filter { it !in to }.forEach { out += Change.Pr(it, removed = true) }
    }
    return out
}

private fun textField(e: LogEvent): String? {
    if (e.kind != Kind.ISSUE_UPDATED) return null
    val keys = e.fields.keys
    return keys.singleOrNull()?.takeIf { it in TEXT_FIELDS }
}

private fun continues(prev: LogEvent, next: LogEvent): Boolean {
    val field = textField(prev) ?: return false
    return field == textField(next) && prev.actor == next.actor && next.at - prev.at <= COALESCE_WINDOW_MS
}

/**
 * Adjacent saves of one text field by one member become one event: the text before the first, the text after the
 * last, the position and time of the last. Idempotent, so what the server already folded folds again with what came live.
 */
internal fun foldTextEdits(history: List<LogEvent>): List<LogEvent> {
    val out = mutableListOf<LogEvent>()
    for (e in history) {
        val prev = out.lastOrNull()
        if (prev != null && continues(prev, e)) {
            val field = textField(e)!!
            val merged = JsonObject(
                mapOf(
                    field to JsonObject(
                        mapOf(
                            "from" to (prev.fields.pair(field)?.get("from") ?: JsonNull),
                            "to" to (e.fields.pair(field)?.get("to") ?: JsonNull),
                        ),
                    ),
                ),
            )
            out[out.lastIndex] = e.copy(payload = merged)
        } else {
            out += e
        }
    }
    return out
}

/** A claim is news when it starts one: the first, after a release, or by someone else or from another session. Renewals say nothing. */
private fun claimChange(ev: LogEvent, previous: LogEvent?): Change? {
    if (ev.kind == Kind.ISSUE_RELEASED) return Change.Released
    val member = ev.fields.text("member")
    val session = ev.fields.text("session").orEmpty()
    if (previous?.kind == Kind.ISSUE_CLAIMED && previous.fields.text("member") == member && previous.fields.text("session").orEmpty() == session) return null
    return Change.Claimed(session, ev.fields.text("label"))
}

/**
 * One entry per thing that happened, oldest first. [held] are files waiting for a comment that is not sent yet.
 * [viewed] is the issue being read, to word a link written from the other side. [requests] are those known, by id:
 * the ones asked together become one item. A due time reads as the clock in [zone] says it.
 */
fun activityItems(
    rawHistory: List<LogEvent>,
    viewed: String?,
    held: Set<String>,
    requests: Map<String, AgentRequest> = emptyMap(),
    zone: ZoneId,
): List<ActivityItem> {
    val history = foldTextEdits(rawHistory)
    val claims = history.filter { it.kind == Kind.ISSUE_CLAIMED || it.kind == Kind.ISSUE_RELEASED }
    val inComments = history
        .filter { it.kind == Kind.COMMENT_CREATED }
        .flatMap { ((it.fields["attachments"] as? JsonArray).orEmpty()).mapNotNull { a -> (a as? JsonPrimitive)?.contentOrNull } }
        .toSet()
    // The delete that a move leaves on the old key: what brings the issue back from it undoes the move.
    var movedAway = false
    val items = history.flatMap { ev ->
        fun line(change: Change) = listOf<ActivityItem>(ActivityItem.Line(ev, change))
        when (ev.kind) {
            Kind.FILE_ADDED, Kind.FILE_RESTORED, Kind.FILE_REMOVED -> {
                val id = ev.fields.text("id").orEmpty()
                val how = when (ev.kind) {
                    Kind.FILE_REMOVED -> FileHow.Removed
                    Kind.FILE_RESTORED -> FileHow.Restored
                    else -> FileHow.Added
                }
                if (how == FileHow.Added && (id in inComments || id in held)) emptyList()
                else line(Change.File(id, ev.fields.text("name").orEmpty(), how))
            }
            Kind.ISSUE_CLAIMED, Kind.ISSUE_RELEASED -> {
                val change = claimChange(ev, claims.getOrNull(claims.indexOf(ev) - 1))
                if (change == null) emptyList() else line(change)
            }
            Kind.ISSUE_LINKED, Kind.ISSUE_UNLINKED -> {
                val kind = ev.fields.text("kind").orEmpty()
                val from = ev.fields.text("from").orEmpty()
                val to = ev.fields.text("to").orEmpty()
                val removed = ev.kind == Kind.ISSUE_UNLINKED
                val incoming = viewed != null && to == viewed && ev.issueKey != viewed
                line(if (incoming) Change.Link(kind, from, removed, incoming = true) else Change.Link(kind, to, removed, incoming = false))
            }
            Kind.ISSUE_CREATED -> line(if (ev.fields.text("recurrence_id").isNullOrEmpty()) Change.Created else Change.CreatedByRecurrence)
            Kind.ISSUE_UPDATED -> changesOf(ev, zone).map { ActivityItem.Line(ev, it) }
            Kind.ISSUE_PAUSED -> line(Change.Paused)
            Kind.ISSUE_RESUMED -> line(Change.Resumed)
            Kind.ISSUE_DELETED -> {
                movedAway = (ev.fields["moved"] as? JsonPrimitive)?.booleanOrNull == true
                emptyList()
            }
            Kind.ISSUE_RESTORED -> line(if (movedAway) Change.MoveUndone else Change.Restored)
            Kind.ISSUE_MOVED -> line(Change.Moved(ev.fields.text("from").orEmpty()))
            Kind.REQUEST_REOPENED -> line(Change.Reopened(ev.fields.text("id").orEmpty()))
            Kind.COMMENT_CREATED -> listOf(ActivityItem.Comment(ev, ev.fields.text("id").orEmpty()))
            Kind.REQUEST_CREATED -> listOf(ActivityItem.Request(ev, ev.fields.text("id").orEmpty()))
            else -> emptyList()
        }
    }
    return foldBundles(items, requests)
}

/** Each bundle takes the place of its first request, so the inbox and the Activity group by one rule. */
private fun foldBundles(items: List<ActivityItem>, requests: Map<String, AgentRequest>): List<ActivityItem> {
    val asked = items.mapNotNull { (it as? ActivityItem.Request)?.let { i -> requests[i.requestId] } }
    val bundleOf = bundlesOf(asked).flatMap { bundle -> bundle.map { it.id to bundle } }.toMap()
    return items.mapNotNull { item ->
        val bundle = (item as? ActivityItem.Request)?.let { bundleOf[it.requestId] }
        when {
            bundle == null -> item
            bundle.first().id == item.requestId -> ActivityItem.Bundle(item.ev, bundle.map { it.id })
            else -> null
        }
    }
}

/** What the Activity shows: an item of the history, or an issue that mentions this one. */
sealed interface TimelineItem {
    data class Item(val item: ActivityItem) : TimelineItem
    data class Mentioned(val mention: Mention) : TimelineItem
}

/** The activity with each mention of this issue placed at the time it was written, in the order the reader chose. */
fun timeline(items: List<ActivityItem>, mentions: List<Mention>, newestFirst: Boolean): List<TimelineItem> {
    fun timeOf(i: TimelineItem) = when (i) {
        is TimelineItem.Item -> i.item.ev.at
        is TimelineItem.Mentioned -> i.mention.at
    }
    val out = items.map<ActivityItem, TimelineItem> { TimelineItem.Item(it) }.toMutableList()
    for (mention in mentions.sortedBy { it.at }) {
        val at = out.indexOfFirst { timeOf(it) > mention.at }
        out.add(if (at < 0) out.size else at, TimelineItem.Mentioned(mention))
    }
    return if (newestFirst) out.reversed() else out
}
