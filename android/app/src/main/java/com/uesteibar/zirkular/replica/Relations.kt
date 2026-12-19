package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus

/* How issues hang together: sub-issues, links and mentions, as the web reads them (web/src/replica/relations.ts). */

/** The kinds of link, as the server names them (`from <kind> to`). */
object LinkKind {
    const val BLOCKS = "blocks"
    const val RELATES = "relates"
    const val DUPLICATE_OF = "duplicate_of"
    const val PARENT = "parent"
}

private val FINISHED = setOf(IssueStatus.Done.wire, IssueStatus.Canceled.wire)

fun isFinished(status: String): Boolean = status in FINISHED

/** The sub-issues of `parent`: the issues whose parent link points at it. */
fun subIssues(r: Replica, parent: String): List<String> =
    r.links.filter { it.kind == LinkKind.PARENT && it.to == parent }.map { it.from }

fun parentOf(r: Replica, child: String): String? =
    r.links.firstOrNull { it.kind == LinkKind.PARENT && it.from == child }?.to

/** Finished sub-issues, out of all of them. */
data class Progress(val done: Int, val total: Int)

/** Finished sub-issues out of all of them; null for an issue without any. */
fun progress(r: Replica, parent: String): Progress? {
    val subs = subIssues(r, parent).mapNotNull { r.issues[it] }
    if (subs.isEmpty()) return null
    return Progress(done = subs.count { isFinished(it.status) }, total = subs.size)
}

/** The links of one issue, each list in the order the links were made. */
data class Relations(
    val blockedBy: List<String>,
    val blocks: List<String>,
    val related: List<String>,
    val duplicateOf: List<String>,
    val duplicatedBy: List<String>,
)

/** Every link of `key` except the sub-issue ones, read from the side of `key`. */
fun relationsOf(r: Replica, key: String): Relations {
    val blockedBy = mutableListOf<String>()
    val blocks = mutableListOf<String>()
    val related = mutableListOf<String>()
    val duplicateOf = mutableListOf<String>()
    val duplicatedBy = mutableListOf<String>()
    for (l in r.links) {
        when (l.kind) {
            LinkKind.BLOCKS -> if (l.from == key) blocks += l.to else if (l.to == key) blockedBy += l.from
            LinkKind.RELATES -> if (l.from == key) related += l.to else if (l.to == key) related += l.from
            LinkKind.DUPLICATE_OF -> if (l.from == key) duplicateOf += l.to else if (l.to == key) duplicatedBy += l.from
        }
    }
    return Relations(blockedBy = blockedBy, blocks = blocks, related = related, duplicateOf = duplicateOf, duplicatedBy = duplicatedBy)
}

/** The blockers that still hold the issue back: Done and Canceled ones let go. */
fun openBlockers(r: Replica, key: String): List<String> =
    relationsOf(r, key).blockedBy.filter { blocker -> r.issues[blocker]?.let { !isFinished(it.status) } ?: false }

/** Why a link is refused: one calm line, and the two words a picker row shows. */
data class LinkProblem(val line: String, val note: String)

private object Problems {
    val ITSELF = LinkProblem(line = "An issue cannot link to itself", note = "This issue")
    val LINKED = LinkProblem(line = "Already linked", note = "Already linked")
    val LEVELS = LinkProblem(line = "Sub-issues go one level only", note = "One level only")
    val TAKEN = LinkProblem(line = "Already a sub-issue of another issue", note = "Sub-issue")
    val PROJECT = LinkProblem(line = "Issues link only inside the same project", note = "Other project")
    val LOOP = LinkProblem(line = "That would make a loop of blockers", note = "Would loop")
}

/** Whether `from` blocks `to`, directly or through others. */
private fun blocksReach(r: Replica, from: String, to: String): Boolean {
    val seen = mutableSetOf<String>()
    val queue = ArrayDeque(listOf(from))
    while (queue.isNotEmpty()) {
        val at = queue.removeLast()
        if (at == to) return true
        if (!seen.add(at)) continue
        for (l in r.links) if (l.kind == LinkKind.BLOCKS && l.from == at) queue += l.to
    }
    return false
}

/**
 * Why `from` and `to` cannot be linked this way, as one calm line and as the two words a picker row shows;
 * null when they can. The server decides in the end (same rules); this says it before the request.
 */
fun linkProblem(r: Replica, kind: String, from: String, to: String): LinkProblem? {
    if (from == to) return Problems.ITSELF
    if (r.issues[from]?.projectId != r.issues[to]?.projectId) return Problems.PROJECT
    if (r.links.any { (it.from == from && it.to == to) || (it.from == to && it.to == from) }) return Problems.LINKED
    if (kind == LinkKind.BLOCKS) return if (blocksReach(r, to, from)) Problems.LOOP else null
    if (kind != LinkKind.PARENT) return null
    // `from` becomes a sub-issue of `to`.
    if (parentOf(r, to) != null || subIssues(r, from).isNotEmpty()) return Problems.LEVELS
    if (parentOf(r, from) != null) return Problems.TAKEN
    return null
}

/** The open sub-issues that close with their parent, and the ones that stay open. */
data class ClosePlan(val close: List<Issue>, val stay: List<Issue>)

/**
 * Closing a parent takes its open sub-issues with it, except those a human may not move:
 * an agent's issue only goes back to Backlog (law 13), so it stays open.
 */
fun closePlan(r: Replica, parent: String, me: String): ClosePlan {
    val open = subIssues(r, parent).mapNotNull { r.issues[it] }.filter { !isFinished(it.status) }
    val (stay, close) = open.partition { lockOwner(r, it, me) != null }
    return ClosePlan(close = close, stay = stay)
}

/** The issues that name `key` in their description or a comment and still exist: one entry each, the latest mention, oldest first. */
fun mentionsOf(r: Replica, key: String): List<Mention> {
    val latest = LinkedHashMap<String, Mention>()
    for (m in r.mentions) {
        if (m.to != key || m.from !in r.issues) continue
        val seen = latest[m.from]
        if (seen == null || m.at >= seen.at) latest[m.from] = m
    }
    return latest.values.sortedBy { it.at }
}
