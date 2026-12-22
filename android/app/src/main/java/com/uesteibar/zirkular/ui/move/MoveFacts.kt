package com.uesteibar.zirkular.ui.move

import com.uesteibar.zirkular.api.MovePreview
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.allowedAgents
import com.uesteibar.zirkular.replica.isPersonal

/** A part of a fact; the [strong] ones are what the eye is after. */
data class Run(val text: String, val strong: Boolean = false)

/** The glyph of a fact. [Sub] is a sub-issue going along, listed under [Subs] with none. */
enum class FactIcon { Subs, Sub, Keys, Epic, Link, Member, Request, Private }

data class MoveFact(val icon: FactIcon, val runs: List<Run>) {
    val text: String get() = runs.joinToString("") { it.text }
}

/** A key that a move, or the Undo of one, replaced. */
data class KeyMove(val from: String, val to: String)

/** How a link reads from the issue that leaves: as its `from`, then as its `to`. */
private val LINK_WORDS: Map<String, Pair<String, String>> = mapOf(
    LinkKind.BLOCKS to ("blocks" to "blocked by"),
    LinkKind.RELATES to ("related to" to "related to"),
    LinkKind.DUPLICATE_OF to ("duplicate of" to "duplicated by"),
    LinkKind.PARENT to ("sub-issue of" to "sub-issue"),
)

/** "A", "A and B", "A, B, and C": the web's English list. */
private fun listed(items: List<String>): String = when (items.size) {
    0, 1 -> items.firstOrNull().orEmpty()
    2 -> "${items[0]} and ${items[1]}"
    else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
}

private fun plain(text: String) = Run(text)

private fun strong(text: String) = Run(text, strong = true)

/**
 * Everything a move of an issue with sub-issues takes and leaves, in the web's words and order, as the preview told
 * it. [source] and [target] are project ids.
 */
fun moveFacts(view: Replica, preview: MovePreview, source: String, target: String): List<MoveFact> {
    val issues = preview.issues
    val removed = preview.removed
    val root = issues.firstOrNull()?.from
    val from = view.projects[source]?.name.orEmpty()
    val to = view.projects[target]
    val moving = issues.map { it.from }.toSet()
    fun member(id: String) = strong(view.members[id]?.name ?: id)

    return buildList {
        fun fact(icon: FactIcon, vararg runs: Run) = add(MoveFact(icon, runs.toList()))
        val subs = issues.drop(1)
        if (subs.isNotEmpty()) {
            fact(FactIcon.Subs, strong(if (subs.size == 1) "1 sub-issue moves with it" else "${subs.size} sub-issues move with it"))
            subs.forEach { fact(FactIcon.Sub, plain("${it.from} · ${it.title}")) }
        }
        if (issues.size > 1) {
            val join = if (issues.size == 2) "and" else "to"
            fact(FactIcon.Keys, plain("New keys "), strong("${issues.first().to} $join ${issues.last().to}"), plain(". Old keys stop working."))
        }
        val epics = removed.epics.map { it.name }.distinct()
        if (epics.isNotEmpty()) {
            fact(FactIcon.Epic, plain("Leaves the ${if (epics.size == 1) "epic" else "epics"} "), strong(listed(epics)))
        }
        for (link in removed.links) {
            val outgoing = link.from in moving
            val mine = if (outgoing) link.from else link.to
            val other = if (outgoing) link.to else link.from
            val words = LINK_WORDS[link.kind]?.let { if (outgoing) it.first else it.second } ?: link.kind
            val which = if (mine != root) " from $mine" else ""
            fact(FactIcon.Link, plain("Removes "), strong("$words $other"), plain("$which, which stays in $from"))
        }
        for ((id, gone) in removed.assignees.groupBy { it.member }) {
            fact(FactIcon.Member, member(id), plain(" cannot use ${to?.name.orEmpty()} and is removed from ${listed(gone.map { it.key })}"))
        }
        for (r in removed.requests) {
            fact(FactIcon.Request, plain("The request “${r.title}” to "), member(r.to), plain(" on ${r.key} is withdrawn"))
        }
        if (to != null && isPersonal(to) && allowedAgents(view, to).isEmpty()) {
            fact(FactIcon.Private, strong("Only you"), plain(" will see them."))
        }
    }
}

/** What the toast says once an issue has moved: it went to [project], is [key] now, and took [subIssues] along. */
fun movedToast(project: String, key: String, subIssues: Int): String {
    val along = when (subIssues) {
        0 -> ""
        1 -> " · 1 sub-issue"
        else -> " · $subIssues sub-issues"
    }
    return "Moved to $project as $key$along"
}

/**
 * The key that a page opened on [key] shows now: a page follows the moves and Undos made after it opened ([since]
 * is how many there were then), so that Back does not land on a key that is gone. A page opened later keeps its key,
 * and an old one reads "not found" there.
 */
fun movedKey(key: String, moves: List<KeyMove>, since: Int): String =
    moves.drop(since).fold(key) { at, move -> if (move.from == at) move.to else at }
