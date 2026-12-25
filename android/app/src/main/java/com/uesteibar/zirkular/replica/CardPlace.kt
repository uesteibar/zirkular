package com.uesteibar.zirkular.replica

/** Where a card stood: its status, and the cards right above and right below it in that column. */
data class CardPlace(val status: String, val above: String? = null, val below: String? = null)

/** The issues of a project in one status, top to bottom. */
internal fun columnOf(r: Replica, project: String, status: String): List<Issue> =
    r.issues.values.filter { it.projectId == project && it.status == status }.sortedWith(byRank)

/** Where an issue stands now, for the Undo of what is about to move it. */
fun placeOf(r: Replica, issue: Issue): CardPlace {
    val column = columnOf(r, issue.projectId, issue.status)
    val at = column.indexOfFirst { it.key == issue.key }
    return CardPlace(issue.status, column.getOrNull(at - 1)?.key, column.getOrNull(at + 1)?.key)
}

/**
 * The way back to [place]: beside one of its neighbours that is still in the column, or on top of it. Never both: with
 * other cards between them by now, the rank halfway can be the one of a card that is there.
 */
internal fun wayBack(r: Replica, issue: Issue, place: CardPlace): Drop {
    val column = columnOf(r, issue.projectId, place.status).mapTo(mutableSetOf()) { it.key }
    return when {
        place.above in column -> Drop(place.status, after = place.above)
        place.below in column -> Drop(place.status, before = place.below)
        else -> Drop(place.status)
    }
}

/** The rank an issue gets when it changes status: on top of the new column, as the server does. */
internal fun topRank(r: Replica, project: String, to: String): String =
    rankFor(columnOf(r, project, to), Placement(), own = null) ?: "a0"
