package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import java.time.ZonedDateTime
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Saved views: a name, filters and a display that a project keeps for everyone who sees it, and which issues they
 * hold. The server (`src/views.rs`), the web and the phone are held to one list of cases, `parity/view-filters.json`.
 */

/** The most characters a view's name may have. */
const val VIEW_NAME_MAX = 80

private const val COPY_SUFFIX = " copy"

/** The value of an assignee filter that stands for whoever reads the view. */
const val FILTER_ME = "me"

/** The value that stands for no assignee, epic, label, due date or complexity. */
const val FILTER_NONE = "none"

/** What a filter looks at, in the order the menu lists them. */
enum class FilterField(val wire: String, val label: String) {
    Status("status", "Status"),
    Assignee("assignee", "Assignee"),
    Epic("epic", "Epic"),
    Label("label", "Label"),
    Due("due", "Due date"),
    Complexity("complexity", "Complexity"),
}

/** The words of a due filter. */
enum class DueWord(val wire: String, val label: String) {
    Overdue("overdue", "Overdue"),
    Today("today", "Today"),
    NextSevenDays("next_7_days", "Next 7 days"),
    None(FILTER_NONE, "No due date"),
}

/** One filter as the wire has it: a field or value this build does not know still reads, and is sent back as it came. */
@Serializable
data class ViewFilter(val field: String, val op: String, val values: List<String>) {
    val isNot: Boolean get() = op == IS_NOT

    companion object {
        const val IS = "is"
        const val IS_NOT = "is_not"
    }
}

/** How a view is shown. `canceled` and `sub_issues` also say what it holds. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ViewDisplay(
    @EncodeDefault val layout: String = "list",
    /** Of List and Board: `none`, `epic` or `assignee`. */
    @EncodeDefault val group: String = "none",
    /** Of Daily: `status` or `none`. */
    @EncodeDefault @SerialName("daily_group") val dailyGroup: String = "status",
    @EncodeDefault val done: Boolean = false,
    @EncodeDefault val canceled: Boolean = false,
    @EncodeDefault @SerialName("sub_issues") val subIssues: Boolean = true,
)

/** The keys of a display that a write carries; the others stay as they are. */
@Serializable
data class ViewDisplayPatch(
    val layout: String? = null,
    val group: String? = null,
    @SerialName("daily_group") val dailyGroup: String? = null,
    val done: Boolean? = null,
    val canceled: Boolean? = null,
    @SerialName("sub_issues") val subIssues: Boolean? = null,
) {
    fun over(display: ViewDisplay): ViewDisplay = ViewDisplay(
        layout = layout ?: display.layout,
        group = group ?: display.group,
        dailyGroup = dailyGroup ?: display.dailyGroup,
        done = done ?: display.done,
        canceled = canceled ?: display.canceled,
        subIssues = subIssues ?: display.subIssues,
    )
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SavedView(
    val id: String,
    @SerialName("project_id") val projectId: String,
    val name: String,
    @EncodeDefault val filters: List<ViewFilter> = emptyList(),
    @EncodeDefault val display: ViewDisplay = ViewDisplay(),
    /** Fractional index: the order of a project's views. */
    val rank: String = "",
    @SerialName("maker_id") val makerId: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
)

/** A project's views in the order of their pills. */
fun projectViews(r: Replica, projectId: String): List<SavedView> =
    r.views.values.filter { it.projectId == projectId }.sortedWith(compareBy({ it.rank }, { it.id }))

/** The name of a copy, cut to what a name may hold. */
fun copyName(name: String): String = (name + COPY_SUFFIX).take(VIEW_NAME_MAX)

/** Who reads the filters and when: what `me` and the words of a due filter stand for. */
data class FilterReading(val me: String, val now: ZonedDateTime) {
    /** Whether [issue] passes every one of [filters]. */
    fun passes(issue: Issue, filters: List<ViewFilter>): Boolean =
        filters.all { filter -> fieldOf(filter)?.let { matches(issue, it, filter.values) != filter.isNot } ?: true }

    private fun matches(issue: Issue, field: FilterField, values: List<String>): Boolean = when (field) {
        FilterField.Status -> issue.status in values
        FilterField.Assignee -> (issue.assigneeId.orNone()) in values || (FILTER_ME in values && issue.assigneeId == me)
        FilterField.Epic -> issue.epicId.orNone() in values
        FilterField.Label ->
            (issue.labels.isEmpty() && FILTER_NONE in values) || issue.labels.any { label -> values.any { sameLabel(it, label) } }
        FilterField.Due -> values.any { matchesDue(issue, it) }
        FilterField.Complexity -> issue.complexity.orNone() in values
    }

    private fun matchesDue(issue: Issue, word: String): Boolean {
        val today = now.toLocalDate()
        val day = dueOf(issue, now.zone)?.day
        return when (word) {
            DueWord.Overdue.wire -> isOverdue(issue, now)
            DueWord.Today.wire -> day == isoDay(today)
            DueWord.NextSevenDays.wire -> day != null && day >= isoDay(today) && day <= isoDay(today.plusDays(DAYS_AFTER_TODAY))
            DueWord.None.wire -> day == null
            else -> false
        }
    }
}

/** The days `next_7_days` covers after today. */
private const val DAYS_AFTER_TODAY = 6L

private fun String?.orNone(): String = if (isNullOrEmpty()) FILTER_NONE else this

/** The field of [filter], or null for one a newer server knows. */
fun fieldOf(filter: ViewFilter): FilterField? = FilterField.entries.firstOrNull { it.wire == filter.field }

/** Two spellings of one label, as the server compares them: ASCII case does not count. */
fun sameLabel(a: String, b: String): Boolean =
    a.length == b.length && a.indices.all { asciiLowercase(a[it]) == asciiLowercase(b[it]) }

private fun asciiLowercase(c: Char): Char = if (c in 'A'..'Z') c.lowercaseChar() else c

/** Whether [filters] ask for the issues in [status] by name: its group is then open, whatever the switch says. */
fun asksForStatus(filters: List<ViewFilter>, status: String): Boolean =
    filters.any { it.field == FilterField.Status.wire && !it.isNot && status in it.values }

/** The issues that are no one's sub-issue. Filters never bring a sub-issue back. */
fun withoutSubIssues(issues: List<Issue>, links: List<IssueLink>): List<Issue> {
    val subs = links.filter { it.kind == LinkKind.PARENT }.mapTo(HashSet()) { it.from }
    return if (subs.isEmpty()) issues else issues.filter { it.key !in subs }
}

/** The ones of [issues] that a view with these [filters] and this [display] holds for [me] at [now]. */
fun issuesHeld(
    issues: List<Issue>,
    links: List<IssueLink>,
    filters: List<ViewFilter>,
    display: ViewDisplay,
    me: String,
    now: ZonedDateTime,
): List<Issue> {
    val reading = FilterReading(me, now)
    val canceled = display.canceled || asksForStatus(filters, IssueStatus.Canceled.wire)
    val offered = if (display.subIssues) issues else withoutSubIssues(issues, links)
    return offered.filter { (canceled || it.status != IssueStatus.Canceled.wire) && reading.passes(it, filters) }
}
