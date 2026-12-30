package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.replica.AgentRequest
import kotlinx.serialization.json.JsonObject

/** Two requests open together on one issue make a group; one stays a plain row. */
const val GROUP_MIN = 2
private const val GROUP_PREFIX = "issue:"
private const val OLDER_SEPARATOR = "@"
private const val DAY_MS = 24L * 60L * 60L * 1000L

sealed interface InboxEntry {
    val id: String

    data class One(override val id: String, val request: AgentRequest) : InboxEntry
    data class Group(override val id: String, val issueKey: String, val requests: List<AgentRequest>) : InboxEntry
}

data class GroupedInbox(val pending: List<InboxEntry>, val answered: List<InboxEntry>)

data class SplitAnswered(val recent: List<InboxEntry>, val older: List<InboxEntry>)

data class WaitingBanner(val id: String, val waiting: List<AgentRequest>, val answer: String)

/** The latest group of an issue is `issue:KEY`; an older one adds `@<firstId>`. */
fun groupId(issueKey: String, olderFirstId: String? = null): String =
    GROUP_PREFIX + issueKey + (if (olderFirstId != null) OLDER_SEPARATOR + olderFirstId else "")

fun groupIssueKey(id: String): String? =
    if (id.startsWith(GROUP_PREFIX)) id.removePrefix(GROUP_PREFIX).substringBefore(OLDER_SEPARATOR) else null

/** Who a request page says was asked: the reader, or the other member's short name. */
fun askedWho(request: AgentRequest, meId: String, shortName: (String) -> String?): String =
    if (request.to == meId) "you" else shortName(request.to) ?: "someone else"

private val byAsked = Comparator<AgentRequest> { a, b -> a.createdAt.compareTo(b.createdAt) }
private fun answeredAt(r: AgentRequest): Long = r.answer?.at ?: 0L
private fun endsAt(r: AgentRequest): Long = if (r.state == AgentRequest.PENDING) Long.MAX_VALUE else answeredAt(r)

/** Requests whose lifetimes (asked until answered) touch one another, directly or through a third. */
private fun overlapping(rs: List<AgentRequest>): List<List<AgentRequest>> {
    val clusters = mutableListOf<MutableList<AgentRequest>>()
    var reach = Long.MIN_VALUE
    for (r in rs.sortedWith(byAsked)) {
        if (clusters.isNotEmpty() && r.createdAt <= reach) {
            clusters.last().add(r)
        } else {
            clusters.add(mutableListOf(r))
        }
        reach = maxOf(reach, endsAt(r))
    }
    return clusters
}

/**
 * The requests that make one group. With something pending: all the pending requests plus those
 * answered since the oldest of them was asked. With nothing pending: requests that were open at
 * the same time. Derived from the data alone, so a reload does not change the shape of a group.
 */
private fun clusters(rs: List<AgentRequest>): List<List<AgentRequest>> =
    overlapping(rs).flatMap { c ->
        val open = c.filter { it.state == AgentRequest.PENDING }
        if (open.isEmpty()) {
            listOf(c)
        } else {
            val since = open.minOf { it.createdAt }
            val kept = c.filter { endsAt(it) >= since }
            val before = c.filter { endsAt(it) < since }
            listOf(kept) + overlapping(before)
        }
    }

private fun entryDoneAt(e: InboxEntry): Long = when (e) {
    is InboxEntry.One -> answeredAt(e.request)
    is InboxEntry.Group -> e.requests.maxOfOrNull(::answeredAt) ?: 0L
}

/** The newest ask in a row: the time a group shows, and what the pending rows are ordered by. */
private fun newestAsk(e: InboxEntry): Long = when (e) {
    is InboxEntry.One -> e.request.createdAt
    is InboxEntry.Group -> e.requests.maxOf { it.createdAt }
}

/**
 * The Decisions inbox as rows (`web/src/views/requestGroups.ts` `groupInbox`).
 * Pending rows come newest ask first, a tie by id; answered rows newest answer first.
 */
fun groupInbox(all: List<AgentRequest>, me: String): GroupedInbox {
    val byIssue = LinkedHashMap<String, MutableList<AgentRequest>>()
    for (r in all) {
        if (r.to == me && r.state != AgentRequest.WITHDRAWN) {
            byIssue.getOrPut(r.issueKey) { mutableListOf() }.add(r)
        }
    }
    val pending = mutableListOf<InboxEntry>()
    val answered = mutableListOf<InboxEntry>()
    for ((issue, rs) in byIssue) {
        val found = clusters(rs).sortedWith { a, b -> byAsked.compare(a.first(), b.first()) }
        found.forEachIndexed { i, members ->
            val isOpen = members.any { it.state == AgentRequest.PENDING }
            val entry: InboxEntry = if (members.size >= GROUP_MIN) {
                InboxEntry.Group(
                    id = groupId(issue, if (i < found.lastIndex) members.first().id else null),
                    issueKey = issue,
                    requests = members,
                )
            } else {
                InboxEntry.One(id = members.first().id, request = members.first())
            }
            if (isOpen) pending += entry else answered += entry
        }
    }
    return GroupedInbox(
        pending = pending.sortedWith(compareByDescending<InboxEntry> { newestAsk(it) }.thenBy { it.id }),
        answered = answered.sortedByDescending(::entryDoneAt),
    )
}

/**
 * The bundles among the requests of one issue: what the inbox shows as a group, by the same rule,
 * each for one recipient. Requests asked alone are not in the result, nor are withdrawn ones.
 */
fun bundlesOf(rs: List<AgentRequest>): List<List<AgentRequest>> {
    val byRecipient = LinkedHashMap<String, MutableList<AgentRequest>>()
    for (r in rs) {
        if (r.state != AgentRequest.WITHDRAWN) {
            byRecipient.getOrPut(r.to) { mutableListOf() }.add(r)
        }
    }
    return byRecipient.values
        .flatMap(::clusters)
        .filter { it.size >= GROUP_MIN }
        .map { it.sortedWith(byAsked) }
}

/** The banners of the requests on one issue that wait for `me`: one per bundle, one per request outside any. */
fun waitingBanners(rs: List<AgentRequest>, me: String): List<WaitingBanner> {
    val bundles = bundlesOf(rs)
    val inBundle = bundles.flatten().map { it.id }.toSet()
    fun pendingForMe(r: AgentRequest) = r.state == AgentRequest.PENDING && r.to == me
    val groups = bundles + rs.filter { pendingForMe(it) && it.id !in inBundle }.map { listOf(it) }
    return groups
        .map { b -> b.first() to b.filter(::pendingForMe) }
        .filter { (_, w) -> w.isNotEmpty() }
        .sortedWith { (a, _), (b, _) -> byAsked.compare(a, b) }
        .map { (first, waiting) -> WaitingBanner(id = first.id, waiting = waiting, answer = waiting.first().id) }
}

/** Splits answered rows, newest first, into those answered less than a day ago and the rest. */
fun splitAnswered(entries: List<InboxEntry>, now: Long): SplitAnswered {
    val recent = mutableListOf<InboxEntry>()
    val older = mutableListOf<InboxEntry>()
    for (e in entries) {
        if (now - entryDoneAt(e) < DAY_MS) recent += e else older += e
    }
    return SplitAnswered(recent, older)
}

/**
 * The entry a route opens: the row or group holding `id`, or for a withdrawn request (no longer a row),
 * that request alone so the detail can say it was withdrawn.
 */
fun entryFor(
    id: String,
    entries: List<InboxEntry>,
    all: Map<String, AgentRequest>,
    me: String,
): InboxEntry? {
    val found = entries.firstOrNull { it.id == id }
        ?: entries.firstOrNull { it is InboxEntry.Group && it.requests.any { r -> r.id == id } }
    if (found != null) return found
    val r = all[id]
    return if (r != null && r.to == me && r.state == AgentRequest.WITHDRAWN) {
        InboxEntry.One(id = id, request = r)
    } else {
        null
    }
}

/** What every number of pending decisions counts, as the Pulse does: the requests that wait for me, each of a group on its own. */
fun pendingRequests(all: List<AgentRequest>, me: String): List<AgentRequest> = all.filter { it.state == AgentRequest.PENDING && it.to == me }

fun pendingRequestCount(all: List<AgentRequest>, me: String): Int = pendingRequests(all, me).size

fun answeredCount(rs: List<AgentRequest>): Int = rs.count { it.state == AgentRequest.ANSWERED }

private fun firstLine(s: String): String = s.substringBefore('\n')

/** One line for a folded section: what was answered. */
fun answerSummary(r: AgentRequest): String =
    r.answer?.let { firstLine(summarize(r, it)).ifEmpty { "Answered" } }.orEmpty()

/** The note that came with an answer, shown after it. Nothing when the answer is the words themselves. */
fun answerNote(r: AgentRequest): String {
    val a = r.answer ?: return ""
    if (a.via == com.uesteibar.zirkular.replica.Answer.VIA_ELSEWHERE) return a.where.orEmpty()
    return firstLine(plainAnswer(noteOfAnswer(a).orEmpty()))
}

/** Distinct askers of a group, in the order they first asked. */
fun askers(rs: List<AgentRequest>): List<String> = rs.map { it.from }.distinct()

// ---- Bundle / Group helpers (web/src/views/inboxGroup/groupModel.ts) ----

fun isOpen(r: AgentRequest): Boolean = r.state == AgentRequest.PENDING
fun openOf(rs: List<AgentRequest>): List<AgentRequest> = rs.filter(::isOpen)

/** The app every open request is about, when they all name the same one. */
fun sharedApp(rs: List<AgentRequest>): AppInfo? {
    val open = openOf(rs)
    val first = open.firstOrNull()?.parsedApp() ?: return null
    return if (open.all { it.parsedApp()?.domain == first.domain }) first else null
}

fun openLabel(rs: List<AgentRequest>): String {
    val n = openOf(rs).size
    return if (n > 0) "$n open" else "All answered"
}

data class RecommendedPick(
    val request: AgentRequest,
    val blockId: String,
    val optionId: String,
    val label: String,
)

/** Open lone choices that come with a recommendation: each sends on its pick, so "Accept recommended" can send it. */
fun recommendedPicks(rs: List<AgentRequest>): List<RecommendedPick> =
    openOf(rs).mapNotNull { request ->
        if (!sendsOnPick(request)) return@mapNotNull null
        val b = answerBlocks(request).firstOrNull() as? DecisionBlock.Choice ?: return@mapNotNull null
        val rec = b.options.firstOrNull { it.recommended } ?: return@mapNotNull null
        RecommendedPick(request = request, blockId = b.id, optionId = rec.id, label = rec.label)
    }

fun pickAnswer(p: RecommendedPick): AnswerDraft = AnswerDraft(
    values = JsonObject(
        mapOf(p.blockId to BlockValue.Choice(option = p.optionId, label = p.label).toJsonObject()),
    ),
)

fun acceptLabel(n: Int): String = "Accept $n recommended"

/** The next open request after `fromId`, wrapping round. `fromId` itself is skipped. */
fun nextOpenId(rs: List<AgentRequest>, fromId: String): String? {
    val at = rs.indexOfFirst { it.id == fromId }
    val after = if (at < 0) rs else rs.subList(at + 1, rs.size) + rs.subList(0, at)
    return after.firstOrNull { it.id != fromId && isOpen(it) }?.id
}

/** What an answer says on its toast: its first line. */
fun answerLine(r: AgentRequest, d: DecisionDraft, approved: Boolean? = null): String =
    firstLine(summarizeDraft(r, d, approved)).ifEmpty { "Answered" }

/** The entry that opens after `closedId` leaves the pending list. */
fun nextEntryId(pending: List<InboxEntry>, closedId: String): String? {
    val at = pending.indexOfFirst { it.id == closedId }
    val left = pending.filterNot { it.id == closedId }
    val idx = if (at < 0) 0 else at
    return left.getOrNull(idx)?.id ?: left.getOrNull(idx - 1)?.id
}

fun entryUnread(e: InboxEntry, seenIds: Set<String>): Boolean = when (e) {
    is InboxEntry.One -> e.request.state == AgentRequest.PENDING && e.request.id !in seenIds
    is InboxEntry.Group -> e.requests.any { it.state == AgentRequest.PENDING && it.id !in seenIds }
}

/** What a link to a request shows. */
sealed interface LinkedRequest {
    data class Found(val entry: InboxEntry) : LinkedRequest

    /** Unknown so far: a push can open the app before sync has delivered its request. */
    data object Awaited : LinkedRequest
    data object Missing : LinkedRequest
}

fun linkedRequest(id: String, all: Map<String, AgentRequest>, me: String, caughtUp: Boolean): LinkedRequest {
    val grouped = groupInbox(all.values.toList(), me)
    val entry = entryFor(id, grouped.pending + grouped.answered, all, me)
        ?: all[id]?.let { InboxEntry.One(it.id, it) }
    return when {
        entry != null -> LinkedRequest.Found(entry)
        caughtUp -> LinkedRequest.Missing
        else -> LinkedRequest.Awaited
    }
}
