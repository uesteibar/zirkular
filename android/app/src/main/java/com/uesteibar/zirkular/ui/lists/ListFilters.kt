package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind

/*
 * Issue filtering, matching `web/src/views/filters.ts`.
 * Within one kind, an issue matches if it has ANY selected value.
 * Across kinds, an issue must pass EVERY kind that has a selection.
 */

/** Sentinel value selecting issues with no assignee or no epic. */
const val FILTER_NONE = "none"

enum class FilterKind(val label: String) {
    Epic("Epic"),
    Assignee("Assignee"),
    Label("Label"),
}

data class IssueFilters(
    val epic: List<String> = emptyList(),
    val assignee: List<String> = emptyList(),
    val label: List<String> = emptyList(),
) {
    fun values(kind: FilterKind): List<String> = when (kind) {
        FilterKind.Epic -> epic
        FilterKind.Assignee -> assignee
        FilterKind.Label -> label
    }

    fun isEmpty(): Boolean = epic.isEmpty() && assignee.isEmpty() && label.isEmpty()

    fun count(includeEpic: Boolean = true): Int =
        (if (includeEpic) epic.size else 0) + assignee.size + label.size

    fun withoutEpic(): IssueFilters = copy(epic = emptyList())

    companion object {
        val NONE = IssueFilters()
    }
}

fun hasFilters(filters: IssueFilters, includeEpic: Boolean = true): Boolean =
    filters.count(includeEpic = includeEpic) > 0

fun matchesFilter(issue: Issue, filters: IssueFilters): Boolean {
    if (filters.epic.isNotEmpty() && (issue.epicId ?: FILTER_NONE) !in filters.epic) return false
    if (filters.assignee.isNotEmpty() && (issue.assigneeId ?: FILTER_NONE) !in filters.assignee) return false
    if (filters.label.isNotEmpty() && issue.labels.none { it in filters.label }) return false
    return true
}

fun applyFilters(issues: List<Issue>, filters: IssueFilters): List<Issue> =
    if (filters.isEmpty()) issues else issues.filter { matchesFilter(it, filters) }

/** The issues that are no one's sub-issue. Filters never bring a sub-issue back. */
fun withoutSubIssues(issues: List<Issue>, links: List<IssueLink>): List<Issue> {
    val subs = links.filter { it.kind == LinkKind.PARENT }.mapTo(HashSet()) { it.from }
    return if (subs.isEmpty()) issues else issues.filter { it.key !in subs }
}

fun toggleFilter(filters: IssueFilters, kind: FilterKind, value: String): IssueFilters {
    fun List<String>.toggle(): List<String> = if (value in this) filterNot { it == value } else this + value
    return when (kind) {
        FilterKind.Epic -> filters.copy(epic = filters.epic.toggle())
        FilterKind.Assignee -> filters.copy(assignee = filters.assignee.toggle())
        FilterKind.Label -> filters.copy(label = filters.label.toggle())
    }
}
