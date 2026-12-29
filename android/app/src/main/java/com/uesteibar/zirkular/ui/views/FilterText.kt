package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.COMPLEXITIES
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.DueWord
import com.uesteibar.zirkular.replica.FILTER_ME
import com.uesteibar.zirkular.replica.FILTER_NONE
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_FLOW
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.archivedEpics
import com.uesteibar.zirkular.replica.fieldOf
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.replica.sameLabel

/* The filters of a page: how they change, what a chip says, and the values each field offers. */

private const val ME = "Me"
private const val ME_NOTE = "whoever is looking"
private const val DELETED_EPIC = "Deleted epic"
private const val SOMEONE_WHO_LEFT = "Someone who left"
private const val KIND_HUMAN = "human"

/** The most values a chip names. */
private const val NAMED_VALUES = 2

private val NONE_LABEL = mapOf(
    FilterField.Assignee to "No assignee",
    FilterField.Epic to "No epic",
    FilterField.Label to "No label",
    FilterField.Complexity to "No complexity",
)

/** What more values than a chip names are called. */
private val MANY = mapOf(
    FilterField.Status to "statuses",
    FilterField.Assignee to "people",
    FilterField.Epic to "epics",
    FilterField.Label to "labels",
    FilterField.Due to "due dates",
    FilterField.Complexity to "complexities",
)

/** The fields the menu offers. An epic belongs to one project, so All projects has no Epic filter. */
fun filterFields(projectId: String?): List<FilterField> = FilterField.entries.filter { projectId != null || it != FilterField.Epic }

/** The one filter of [field]. */
fun List<ViewFilter>.of(field: FilterField): ViewFilter? = firstOrNull { it.field == field.wire }

/** With [value] of [field] on or off. The last value takes its filter away; a first one makes it, with "is". */
fun List<ViewFilter>.toggled(field: FilterField, value: String): List<ViewFilter> {
    val filter = of(field) ?: return this + ViewFilter(field.wire, ViewFilter.IS, listOf(value))
    val left = filter.values.filterNot { sameValue(field, it, value) }
    val values = if (left.size < filter.values.size) left else filter.values + value
    return if (values.isEmpty()) without(field.wire) else map { if (it === filter) it.copy(values = values) else it }
}

fun List<ViewFilter>.withOp(field: FilterField, isNot: Boolean): List<ViewFilter> =
    map { if (it.field == field.wire) it.copy(op = if (isNot) ViewFilter.IS_NOT else ViewFilter.IS) else it }

fun List<ViewFilter>.without(field: String): List<ViewFilter> = filterNot { it.field == field }

private fun sameValue(field: FilterField, a: String, b: String): Boolean = if (field == FilterField.Label) sameLabel(a, b) else a == b

/** One value of a field in the menu. */
data class FilterChoice(
    val field: FilterField,
    val value: String,
    val label: String,
    val checked: Boolean = false,
    val note: String? = null,
    val archived: Boolean = false,
) {
    val isNone: Boolean get() = value == FILTER_NONE
}

fun opWords(filter: ViewFilter): String = when {
    filter.values.size > 1 -> if (filter.isNot) "is none of" else "is any of"
    else -> if (filter.isNot) "is not" else "is"
}

/** The values of [filter] in words: up to two by name, more by their number. */
fun valueWords(r: Replica, filter: ViewFilter): String {
    val field = fieldOf(filter)
    if (filter.values.size > NAMED_VALUES) return "${filter.values.size} ${MANY[field] ?: "values"}"
    return filter.values.joinToString(", ") { if (field == null) it else valueLabel(r, field, it) }
}

fun fieldLabel(filter: ViewFilter): String = fieldOf(filter)?.label ?: filter.field

private fun valueLabel(r: Replica, field: FilterField, value: String): String = when (field) {
    FilterField.Status -> STATUS_LABEL[value] ?: value
    FilterField.Assignee -> if (value == FILTER_ME) ME else noneOr(field, value) { r.members[value]?.takeIf(::isActive)?.name ?: SOMEONE_WHO_LEFT }
    FilterField.Epic -> noneOr(field, value) { r.epics[value]?.name ?: DELETED_EPIC }
    FilterField.Label -> noneOr(field, value) { value }
    FilterField.Due -> DueWord.entries.firstOrNull { it.wire == value }?.label ?: value
    FilterField.Complexity -> noneOr(field, value) { COMPLEXITY_LABEL[value] ?: value }
}

private fun noneOr(field: FilterField, value: String, name: () -> String): String =
    if (value == FILTER_NONE) NONE_LABEL.getValue(field) else name()

private fun isActive(member: Member): Boolean = (member.revokedAt ?: 0L) == 0L

/** The values of [field] to pick from, then those a filter has that are gone, so that they can be unticked. */
fun filterChoices(r: Replica, field: FilterField, projectId: String?, filters: List<ViewFilter>): List<FilterChoice> {
    val picked = filters.of(field)?.values.orEmpty()
    val offered = offeredValues(r, field, projectId)
    val gone = picked.filter { value -> offered.none { sameValue(field, it, value) } }
    return (offered + gone).map { value ->
        FilterChoice(
            field = field,
            value = value,
            label = valueLabel(r, field, value),
            checked = picked.any { sameValue(field, it, value) },
            note = ME_NOTE.takeIf { field == FilterField.Assignee && value == FILTER_ME },
            archived = field == FilterField.Epic && r.epics[value]?.archived == true,
        )
    }
}

private fun offeredValues(r: Replica, field: FilterField, projectId: String?): List<String> = when (field) {
    FilterField.Status -> STATUS_FLOW
    FilterField.Assignee ->
        listOf(FILTER_ME, FILTER_NONE) + (activeMembers(r, KIND_HUMAN) + activeMembers(r, Member.KIND_AGENT)).map { it.id }
    FilterField.Epic -> projectId?.let { p -> listOf(FILTER_NONE) + (projectEpics(r, p) + archivedEpics(r, p)).map { it.id } }.orEmpty()
    FilterField.Label -> listOf(FILTER_NONE) + r.labels
    FilterField.Due -> DueWord.entries.map { it.wire }
    FilterField.Complexity -> COMPLEXITIES + FILTER_NONE
}

/** The values of every field that have [query] in their name. */
fun searchChoices(r: Replica, projectId: String?, filters: List<ViewFilter>, query: String): List<FilterChoice> =
    filterFields(projectId).flatMap { filterChoices(r, it, projectId, filters) }.matching(query)

fun List<FilterChoice>.matching(query: String): List<FilterChoice> = filter { it.label.contains(query.trimStart(), ignoreCase = true) }
