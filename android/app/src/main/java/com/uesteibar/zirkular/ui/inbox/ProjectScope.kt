package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.pulse.PICTURES
import com.uesteibar.zirkular.replica.Project

/** The rules of the project switcher on Decisions and Mentions, as `web/src/views/scope/scope.ts`. */
const val ALL_PROJECTS_LABEL = "All projects"

/** A page that keeps its own selection. [wire] is how it is saved. */
enum class ScopePage(val wire: String) { Decisions("decisions"), Mentions("mentions") }

data class Narrowed<T>(val shown: List<T>, val hidden: Int)

data class OfferedProject(val id: String, val count: Int)

/** The stored ids that are in the data. The others stay stored, and count for nothing. */
fun knownPicks(stored: Set<String>, projects: Map<String, Project>): Set<String> =
    stored.filterTo(LinkedHashSet()) { it in projects }

fun knownPicks(stored: List<String>, projects: Map<String, Project>): Set<String> = knownPicks(stored.toSet(), projects)

/** The items of the picked projects, all of them when none is. One whose project is not known yet is not hidden. */
fun <T> narrow(items: List<T>, projectOf: (T) -> String?, picked: Set<String>): Narrowed<T> {
    if (picked.isEmpty()) return Narrowed(items, 0)
    val shown = items.filter { item -> projectOf(item).let { it == null || it in picked } }
    return Narrowed(shown, items.size - shown.size)
}

fun toggled(stored: Set<String>, id: String): Set<String> = if (id in stored) stored - id else stored + id

fun cleared(stored: Set<String>, projects: Map<String, Project>): Set<String> =
    stored.filterTo(LinkedHashSet()) { it !in projects }

fun scopeName(picked: Set<String>, projects: Map<String, Project>): String = when (picked.size) {
    0 -> ALL_PROJECTS_LABEL
    1 -> projects[picked.first()]?.name ?: ALL_PROJECTS_LABEL
    else -> "${picked.size} projects"
}

/** Every project of [ordered], with what waits in each: those with something first, then the rest, both as given. */
fun <T> offeredProjects(ordered: List<String>, items: List<T>, projectOf: (T) -> String?): List<OfferedProject> {
    val counts = items.mapNotNull(projectOf).groupingBy { it }.eachCount()
    return ordered.map { OfferedProject(it, counts[it] ?: 0) }.sortedBy { it.count == 0 }
}

/** The rows of an open list: they take the new counts, and none moves. One that is gone leaves, a new one goes last. */
fun heldOrder(before: List<OfferedProject>, now: List<OfferedProject>): List<OfferedProject> {
    val fresh = now.associateBy { it.id }
    val had = before.mapTo(HashSet()) { it.id }
    return before.mapNotNull { fresh[it.id] } + now.filter { it.id !in had }
}

/** Whose tiles the switcher shows: the picked projects, or the first of the list when none is. */
fun scopePictured(picked: Set<String>, offered: List<OfferedProject>): List<String> {
    val ids = offered.map { it.id }
    return ids.filter { it in picked }.ifEmpty { ids }.take(PICTURES)
}

/** The line under a row of the list. */
fun waitingLine(count: Int, page: ScopePage): String {
    val noun = when (page) {
        ScopePage.Decisions -> "decision"
        ScopePage.Mentions -> "notification"
    }
    return "${if (count == 0) "No" else "$count"} $noun${if (count == 1) "" else "s"}"
}

/** How many hidden rows a bulk action would have changed, had they been shown. */
fun untouched(all: List<InboxRow>, shown: List<InboxRow>, action: BulkAction): Int =
    bulkTargets(all, action).size - bulkTargets(shown, action).size

fun hiddenNote(hidden: Int): String = if (hidden > 0) " · $hidden hidden not touched" else ""
