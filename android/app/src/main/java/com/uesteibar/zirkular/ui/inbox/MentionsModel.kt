package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.ui.markdown.withoutTables
import com.uesteibar.zirkular.api.InboxMark
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Replica
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Notice kinds from `GET /api/me/inbox` (`web/src/views/inbox/rows.ts`). */
object NoticeKind {
    const val MENTION = "mention"
    const val REPLY = "reply"
    const val DESCRIPTION = "description"
}

fun whatHappened(kind: String): String = when (kind) {
    NoticeKind.MENTION -> "mentioned you"
    NoticeKind.REPLY -> "replied to you"
    NoticeKind.DESCRIPTION -> "mentioned you in the description"
    else -> "mentioned you"
}

enum class BulkAction { ReadAll, ArchiveRead, ArchiveAll }

/** Newest first by latest event seq. */
fun byNewest(rows: List<InboxRow>): List<InboxRow> = rows.sortedByDescending { it.latest.seq }

/** The `+N` of a row: notifications behind the one it shows. */
fun moreCount(r: InboxRow): Int = (r.count - 1).coerceAtLeast(0)

fun unreadCount(rows: List<InboxRow>): Int = rows.count { it.unread }

/** The row that opens once `key` is archived: the one below it, else the one above; the first when `key` is not listed. */
fun nextAfterArchive(rows: List<InboxRow>, key: String): String? {
    val at = rows.indexOfFirst { it.issueKey == key }
    if (at < 0) return rows.firstOrNull()?.issueKey
    return (rows.getOrNull(at + 1) ?: rows.getOrNull(at - 1))?.issueKey
}

fun readMark(r: InboxRow): InboxMark = InboxMark(r.issueKey, readThrough = r.latest.seq, archivedThrough = r.archivedThrough)
fun unreadMark(r: InboxRow): InboxMark = InboxMark(r.issueKey, readThrough = 0L, archivedThrough = r.archivedThrough)
fun archiveMark(r: InboxRow): InboxMark = InboxMark(r.issueKey, readThrough = r.latest.seq, archivedThrough = r.latest.seq)
fun previousMark(r: InboxRow): InboxMark = InboxMark(r.issueKey, readThrough = r.readThrough, archivedThrough = r.archivedThrough)

/** The rows a bulk action changes; empty means the action would do nothing. */
fun bulkTargets(rows: List<InboxRow>, action: BulkAction): List<InboxRow> = when (action) {
    BulkAction.ReadAll -> rows.filter { it.unread }
    BulkAction.ArchiveRead -> rows.filter { !it.unread }
    BulkAction.ArchiveAll -> rows
}

/**
 * The rows once `marks` are set, before the server answers. `had` holds rows as they were before an
 * action so the Undo of an archive can restore a row that left the list.
 */
fun applyMarks(rows: List<InboxRow>, marks: List<InboxMark>, had: List<InboxRow> = emptyList()): List<InboxRow> {
    val currentKeys = rows.map { it.issueKey }.toSet()
    val byKey = LinkedHashMap<String, InboxRow>()
    for (r in had) byKey[r.issueKey] = r
    for (r in rows) byKey[r.issueKey] = r
    val markOf = marks.associateBy { it.issueKey }
    val out = mutableListOf<InboxRow>()
    for (r in byKey.values) {
        val m = markOf[r.issueKey]
        if (m == null) {
            if (r.issueKey in currentKeys) out += r
            continue
        }
        if (r.latest.seq <= m.archivedThrough) continue
        out += r.copy(
            readThrough = m.readThrough,
            archivedThrough = m.archivedThrough,
            unread = r.latest.seq > m.readThrough,
        )
    }
    return byNewest(out)
}

/** What on the issue page reached me: comments by id, the description, and the newest comment id (null = description). */
data class ForYou(
    val comments: Set<String>,
    val description: Boolean,
    val newest: String?,
)

fun forYou(r: InboxRow): ForYou = ForYou(
    comments = r.notifications.mapNotNull { it.commentId }.toSet(),
    description = r.notifications.any { it.kind == NoticeKind.DESCRIPTION },
    newest = r.latest.commentId,
)

data class MentionSections(val today: List<InboxRow>, val earlier: List<InboxRow>)

private const val DAY_MS = 24L * 60L * 60L * 1000L

/** Groups newest-first mention rows into Today (within 24h) and Earlier, matching the approved demo. */
fun splitMentionsByAge(rows: List<InboxRow>, now: Long): MentionSections {
    val sorted = byNewest(rows)
    val cutoff = now - DAY_MS
    val today = mutableListOf<InboxRow>()
    val earlier = mutableListOf<InboxRow>()
    for (r in sorted) {
        if (r.latest.at >= cutoff) today += r else earlier += r
    }
    return MentionSections(today, earlier)
}

private val VISIBILITY_KINDS = setOf(
    Kind.ISSUE_DELETED,
    Kind.ISSUE_RESTORED, Kind.ISSUE_MOVED,
    Kind.PROJECT_DELETED,
    Kind.PROJECT_RESTORED,
    Kind.PROJECT_AGENT_INVITED,
    Kind.PROJECT_AGENT_REMOVED,
    Kind.PROJECT_AGENT_ACCESS,
)

/** Whether a log event can change `me`'s Mentions inbox rows (`web/src/views/inbox/rows.ts`). */
fun touchesInbox(e: LogEvent, me: String): Boolean {
    val p = e.fields
    if (e.kind == Kind.INBOX_MARKED) return e.actor == me
    if (e.kind == Kind.COMMENT_CREATED) {
        if (e.actor == me) return false
        val mentions = (p["mentions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val replyToAuthor = (p["reply_to_author"] as? JsonPrimitive)?.contentOrNull
        return me in mentions || replyToAuthor == me
    }
    if (e.kind == Kind.ISSUE_TEXT_SETTLED) {
        if (e.actor == me) return false
        val field = (p["field"] as? JsonPrimitive)?.contentOrNull
        val mentions = (p["mentions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return field == "description" && me in mentions
    }
    return e.kind in VISIBILITY_KINDS
}

private val MENTION_TOKEN = Regex("@\\{(\\w+)\\}")
private val MD_LINK = Regex("\\[([^\\]]+)]\\([^)]+\\)")
private val MD_IMAGE = Regex("!\\[([^\\]]*)]\\([^)]+\\)")
private val MD_DECOR = Regex("[*_`~>#]")
private val WHITESPACE = Regex("\\s+")

/** Renders mention/comment Markdown as clean plain text for a two-line inbox row preview. */
fun mentionPlainText(raw: String, replica: Replica): String {
    val named = MENTION_TOKEN.replace(withoutTables(raw)) { m ->
        val id = m.groupValues[1]
        val member = replica.members[id]
        val project = replica.projects[id]
        when {
            member != null -> "@${member.short}"
            project != null -> project.name
            else -> "@$id"
        }
    }
    val noImages = MD_IMAGE.replace(named) { it.groupValues[1] }
    val noLinks = MD_LINK.replace(noImages) { it.groupValues[1] }
    val plain = MD_DECOR.replace(noLinks, "")
    return WHITESPACE.replace(plain, " ").trim()
}
