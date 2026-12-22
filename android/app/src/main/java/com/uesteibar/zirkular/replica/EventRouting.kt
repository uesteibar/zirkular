package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Workspace

/**
 * What the phone knows when a batch arrives. The one stream carries every workspace of the member;
 * the replica holds the [open] one alone.
 */
data class Place(
    /** Null until the server has said which workspaces there are: every event is then the replica's. */
    val open: Workspace?,
    val all: List<Workspace>,
    val me: String,
    /** Ids of the members the replica of [open] holds, those who left included. */
    val known: Set<String> = emptySet(),
)

/** Where a batch goes: [own] to the replica, and what else has to be asked of the server again. */
data class Routed(
    val own: List<LogEvent>,
    /** The batch says something the events alone cannot build: the open workspace needs a snapshot. */
    val reload: Boolean = false,
    /** Which workspaces the member is in, or as what, may have changed. */
    val accountChanged: Boolean = false,
    /** The place after the batch: renames and new workspaces are in it, so the next batch finds them. */
    val place: Place,
)

/** Sorts a batch of the member's stream by workspace. */
fun route(events: List<LogEvent>, place: Place): Routed {
    val open = place.open
        ?: return Routed(events, reload = events.any { it.kind == Kind.PROJECT_TRANSFERRED }, place = place)
    val slugs = (place.all + open).associate { it.slug to it.id }.toMutableMap()
    val own = mutableListOf<LogEvent>()
    var reload = false
    var accountChanged = false
    for (e in events) {
        if (e.kind in Kind.OF_WORKSPACE) {
            accountChanged = true
            val id = e.fields.text("id") ?: continue
            e.workspace?.let { slugs[it] = id }
            if (id != open.id) continue
            val member = e.fields.text("member")
            if (e.kind == Kind.WORKSPACE_MEMBER_ADDED && (member == place.me || member !in place.known)) reload = true
            own += e
            continue
        }
        if (e.kind == Kind.PROJECT_TRANSFERRED) {
            if (e.fields.text("to") == open.id) reload = true
            if (e.fields.text("from") == open.id) own += e
            continue
        }
        // An account is in no workspace until `workspace.member_added` says so.
        if (e.kind == Kind.MEMBER_JOINED) continue
        when {
            e.workspace == null || slugs[e.workspace] == open.id -> own += e
            // The log is read with today's slugs: a rename made while the phone was away shows first as a stranger.
            e.workspace !in slugs -> {
                accountChanged = true
                reload = true
            }
        }
    }
    return Routed(own, reload, accountChanged, place.copy(all = place.all.renamed(slugs), open = open.renamed(slugs)))
}

private fun Workspace.renamed(slugs: Map<String, String>): Workspace =
    slugs.entries.lastOrNull { it.value == id }?.let { copy(slug = it.key) } ?: this

/** The workspaces with the slugs heard in the batch; one never heard of before joins the list, nameless until `/api/me`. */
private fun List<Workspace>.renamed(slugs: Map<String, String>): List<Workspace> {
    val heard = slugs.filterValues { id -> none { it.id == id } }.map { (slug, id) -> Workspace(id = id, slug = slug, name = slug) }
    return map { it.renamed(slugs) } + heard
}

/** What another workspace has waiting for the reader can change with these. */
private val WAITING_KINDS = setOf(
    Kind.COMMENT_CREATED, Kind.INBOX_MARKED,
    Kind.ISSUE_TEXT_SETTLED, Kind.ISSUE_DELETED, Kind.ISSUE_RESTORED, Kind.ISSUE_MOVED,
    Kind.REQUEST_CREATED, Kind.REQUEST_ANSWERED, Kind.REQUEST_RESOLVED, Kind.REQUEST_REOPENED,
    Kind.PROJECT_DELETED, Kind.PROJECT_RESTORED,
)

/** Whether the counts of the workspaces that are not [open] may be others after [e]. */
fun isCountCue(e: LogEvent, open: Workspace?): Boolean = when (e.kind) {
    Kind.PROJECT_TRANSFERRED, in Kind.OF_WORKSPACE -> true
    in WAITING_KINDS -> e.workspace != open?.slug
    else -> false
}
