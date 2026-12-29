package com.uesteibar.zirkular.ui.newissue

import kotlinx.serialization.Serializable
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_FLOW
import com.uesteibar.zirkular.replica.assignablePeople
import com.uesteibar.zirkular.replica.personalProject
import com.uesteibar.zirkular.replica.referencedFileIds
import com.uesteibar.zirkular.replica.sortedProjects
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import com.uesteibar.zirkular.ui.shell.IssuePicks
import com.uesteibar.zirkular.ui.views.FilledPicks
import java.time.ZoneId

/** The sheet offers the open statuses; canceled and done are for existing issues. */
private const val OFFERED_STATUSES = 5

val NEW_ISSUE_STATUSES: List<String> = STATUS_FLOW.take(OFFERED_STATUSES)

/** The status a sheet opened from the board column [column] starts in; null with no board on screen. */
fun sheetStatus(column: String?): String? =
    column?.let { if (it in NEW_ISSUE_STATUSES) it else IssueStatus.Todo.wire }

/** What the chips of the new-issue sheet hold until Create. */
@Serializable
data class NewIssueDraft(
    val project: String,
    val epic: String? = null,
    val status: String = IssueStatus.Todo.wire,
    val assignee: String? = null,
    val due: Due? = null,
    val complexity: String? = null,
    val labels: List<String> = emptyList(),
    /** Set, Create makes a recurring issue of the sheet's fields instead of an issue. */
    val repeat: RepeatDraft? = null,
    /** What was done about the due date. Null in a new draft and in one an older version saved: see [keptDue]. */
    val dueChoice: DueChoice? = null,
    /** What was done about the repeat. Null in a new draft and in one an older version saved: see [keptRepeat]. */
    val repeatChoice: RepeatChoice? = null,
) {
    /** An epic belongs to one project, so a new project clears it; so does an assignee who cannot take issues there. */
    fun withProject(r: Replica, id: String): NewIssueDraft {
        if (id == project) return this
        val people = assignablePeople(r, id)
        val keep = people == null || people.any { it.id == assignee }
        return copy(project = id, epic = null, assignee = if (keep) assignee else null)
    }

    /** The agent and project an opening asks for: they win over the picks the draft had. */
    fun withPicks(r: Replica, picks: IssuePicks?): NewIssueDraft =
        if (picks == null) this else withProject(r, picks.project).copy(assignee = picks.assignee)

    fun withLabelToggled(label: String): NewIssueDraft =
        copy(labels = if (label in labels) labels - label else labels + label)

    /** A create in Waiting carries what it waits for (law 22). A recurring issue's copies start in Todo. */
    fun asksWhatItWaitsFor(): Boolean = repeat == null && status == IssueStatus.Waiting.wire

    /** A due time is the clock in [zone]. */
    fun toRequest(title: String, description: String, files: List<String>, zone: ZoneId, note: String? = null): NewIssue = NewIssue(
        projectId = project,
        title = title.trim(),
        description = description,
        status = status,
        assigneeId = assignee,
        epicId = epic,
        dueDate = due?.day,
        dueTime = due?.time,
        dueTz = due?.time?.let { zone.id },
        complexity = complexity,
        labels = labels,
        files = files.takeIf { it.isNotEmpty() },
        note = note?.trim()?.takeIf { asksWhatItWaitsFor() && it.isNotEmpty() },
    )

    /** The recurrence [repeat] makes: the sheet's fields are its template, and only those set are sent. */
    fun toRecurrence(title: String, description: String): NewRecurrence {
        val rule = requireNotNull(repeat) { "only a draft that repeats makes a recurrence" }
        return NewRecurrence(
            text = rule.text,
            tz = rule.tz,
            title = title.trim(),
            description = description.ifEmpty { null },
            assigneeId = assignee,
            epicId = epic,
            complexity = complexity,
            labels = labels.ifEmpty { null },
        )
    }
}

/**
 * The draft a sheet opens with. The page it opens from names the project; elsewhere the issue goes to the
 * member's personal project, then the oldest one. On My issues it starts assigned to [me]. The page's filters
 * give what is [filled] and nobody asked for.
 */
fun startDraft(
    r: Replica,
    me: String,
    project: String?,
    onMyIssues: Boolean,
    epic: String? = null,
    dueDate: String? = null,
    status: String? = null,
    filled: FilledPicks = FilledPicks(),
): NewIssueDraft {
    val fallback = personalProject(r.projects, me)?.id ?: sortedProjects(r).firstOrNull()?.id.orEmpty()
    val chosen = project?.takeIf { it in r.projects } ?: fallback
    val inProject = (epic ?: filled.epic)?.takeIf { r.epics[it]?.projectId == chosen }
    return NewIssueDraft(
        project = chosen,
        epic = inProject,
        status = status ?: filled.status ?: IssueStatus.Todo.wire,
        assignee = if (onMyIssues) me else filled.assignee,
        due = (dueDate ?: filled.dueDate)?.let { Due(it) },
        complexity = filled.complexity,
        labels = listOfNotNull(filled.label),
    )
}

/**
 * A kept draft's picks in the sheet as it opens now. The draft keeps its project; [day] and [status], the ones
 * the opening asks for, win; what is gone since is not picked. A replica not read yet says nothing of that.
 */
fun keptPicks(r: Replica, saved: NewIssueDraft, start: NewIssueDraft, day: String?, status: String? = null): NewIssueDraft {
    val choice = keptDue(saved.due, saved.dueChoice, day)
    val repeats = keptRepeat(saved)
    val dated = saved.copy(due = choice.own, dueChoice = choice, repeat = repeats.own, repeatChoice = repeats)
    val timed = if (status != null) dated.copy(status = status) else dated
    if (r.projects.isEmpty()) return timed
    val here = if (timed.project in r.projects) timed else timed.copy(project = start.project, epic = start.epic)
    val people = assignablePeople(r, here.project)
    return here.copy(
        epic = here.epic?.takeIf { r.epics[it]?.projectId == here.project },
        assignee = here.assignee?.takeIf { id -> id in r.members && (people == null || people.any { it.id == id }) },
    )
}

fun canCreate(title: String, uploading: Boolean, busy: Boolean): Boolean =
    title.isNotBlank() && !uploading && !busy

/** A file uploaded for the issue that is not created yet. [inline] is a picture put into the text. */
@Serializable
data class PendingFile(val id: String, val inline: Boolean)

class SortedPending(val link: List<String>, val discard: List<String>)

/**
 * Which pending files go with the issue. A picture is wanted while the text still shows it; a file attached on
 * its own is wanted until it is taken out. Everything else is to be deleted.
 */
fun sortPending(mine: List<PendingFile>, text: String): SortedPending {
    val shown = referencedFileIds(text)
    val (wanted, unwanted) = mine.partition { !it.inline || it.id in shown }
    return SortedPending(link = wanted.map { it.id }, discard = unwanted.map { it.id })
}
