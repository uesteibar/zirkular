package com.uesteibar.zirkular.replica

/** A delete with its restore. They take a thing away or put it back whole, so no history of it says they happened. */
internal class Removal(val gone: String, val back: String, val holds: (Replica, String) -> Boolean)

private val REMOVALS = listOf(
    Removal(Kind.ISSUE_DELETED, Kind.ISSUE_RESTORED) { r, id -> id in r.issues },
    Removal(Kind.EPIC_DELETED, Kind.EPIC_RESTORED) { r, id -> id in r.epics },
    Removal(Kind.VIEW_DELETED, Kind.VIEW_RESTORED) { r, id -> id in r.views },
    Removal(Kind.PROJECT_DELETED, Kind.PROJECT_RESTORED) { r, id -> id in r.projects },
    Removal(Kind.FILE_REMOVED, Kind.FILE_RESTORED) { r, id -> id in r.files },
    Removal(Kind.RECURRENCE_DELETED, Kind.RECURRENCE_RESTORED) { r, id -> id in r.recurrences },
)

/** The delete and restore [kind] is one of. Matches web/src/replica/subjects.ts. */
internal fun removalOf(kind: String): Removal? = REMOVALS.find { it.gone == kind || it.back == kind }

/** What happens to a request or a file is about it, not about the issue it hangs from. */
private val OWN_ID = setOf(
    Kind.REQUEST_CREATED, Kind.REQUEST_ANSWERED, Kind.REQUEST_REOPENED, Kind.REQUEST_RESOLVED,
    Kind.FILE_ADDED, Kind.FILE_REMOVED, Kind.FILE_RESTORED,
)

private val LINK_KINDS = setOf(Kind.ISSUE_LINKED, Kind.ISSUE_UNLINKED)

internal fun isLink(kind: String) = kind in LINK_KINDS

/** The key or id of what an event is about: the two ends of a link, and one thing for every other event. */
internal fun subjectsOf(e: LogEvent): List<String> {
    val p = e.fields
    return when {
        isLink(e.kind) -> listOfNotNull(p.text("from"), p.text("to"))
        e.kind in OWN_ID -> listOfNotNull(p.text("id"))
        e.kind == Kind.WORKSPACE_MEMBER_REMOVED -> listOfNotNull(p.text("member"))
        else -> listOfNotNull(e.issueKey ?: p.text("id"))
    }
}

internal fun shareSubject(a: LogEvent, b: LogEvent): Boolean {
    val subjects = subjectsOf(a)
    return subjectsOf(b).any { it in subjects }
}
