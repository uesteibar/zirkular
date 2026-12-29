package com.uesteibar.zirkular.ui.search

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.projectViews
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.inbox.InboxSegment

/*
 * Search & command palette logic, mirroring `web/src/shell/paletteItems.ts` plus projects and
 * recent items for the phone search screen.
 */

const val RECENT_ISSUES_LIMIT = 6
const val SEARCH_ISSUES_LIMIT = 12
const val RECENT_ITEMS_LIMIT = 8

enum class SearchCommandId {
    GoInbox,
    GoPulse,
    GoMyIssues,
    GoDaily,
    GoProjects,
    GoAllProjects,
    GoMembers,
    GoProfile,
    GoWorkspaceSettings,
    GoNotificationSettings,
    GoDeviceSettings,
    GoMembersAndRoles,
    GoRecurring,
    GoEpics,
    CreateIssue,
    CreateProject,
    CreateEpic,
    ConnectAgent,
    EditTitle,
    AddSubIssue,
    DeleteIssue,
}

enum class SearchCommandGroup {
    GoTo,
    Create,
    Issue,
}

data class SearchCommand(
    val id: SearchCommandId,
    val group: SearchCommandGroup,
    val label: String,
    val matchText: String,
    val requiresWrite: Boolean = false,
    val destructive: Boolean = false,
    /** Listed only once something is typed. */
    val searchOnly: Boolean = false,
    /** The project whose page this leads to. */
    val projectId: String? = null,
)

/** Where Search was opened from, driving contextual commands. */
data class SearchContext(
    val openIssueKey: String? = null,
    val projectId: String? = null,
)

/** The project being read, or else that of the open issue; null when neither is there. */
fun currentProjectId(replica: Replica, context: SearchContext): String? =
    context.projectId?.takeIf { it in replica.projects }
        ?: context.openIssueKey?.let { replica.issues[it]?.projectId }?.takeIf { it in replica.projects }

/** What waits for the reader: the open decisions and the unread mentions of the workspace, counted as the Inbox counts them. */
data class Waiting(val decisions: Int = 0, val mentions: Int = 0)

/** A row of "Waiting for you": it opens the Inbox on its segment. */
data class WaitingRow(val segment: InboxSegment, val label: String)

/** A saved view as Search finds it: its row names the project too. */
data class ViewRow(val view: SavedView, val project: Project)

data class SearchOutput(
    val waiting: List<WaitingRow>,
    val goTo: List<SearchCommand>,
    val create: List<SearchCommand>,
    val issueActions: List<SearchCommand>,
    val issues: List<Issue>,
    val projects: List<Project>,
    val views: List<ViewRow>,
    val members: List<Member>,
) {
    val isEmpty: Boolean
        get() = waiting.isEmpty() &&
            goTo.isEmpty() &&
            create.isEmpty() &&
            issueActions.isEmpty() &&
            issues.isEmpty() &&
            projects.isEmpty() &&
            views.isEmpty() &&
            members.isEmpty()
}

private fun goTo(
    id: SearchCommandId,
    label: String,
    searchOnly: Boolean = false,
    matchText: String = "Go to $label",
    projectId: String? = null,
) = SearchCommand(id, SearchCommandGroup.GoTo, label, matchText, searchOnly = searchOnly, projectId = projectId)

private val PAGE_COMMANDS = listOf(
    // One Inbox holds what the web splits into Decisions and Mentions.
    goTo(SearchCommandId.GoInbox, "Inbox", matchText = "Go to Inbox, Go to Decisions, Go to Mentions"),
    goTo(SearchCommandId.GoPulse, "Pulse"),
    goTo(SearchCommandId.GoMyIssues, "My issues"),
    goTo(SearchCommandId.GoDaily, "Daily", searchOnly = true),
    goTo(SearchCommandId.GoProjects, "Projects"),
    goTo(SearchCommandId.GoAllProjects, "All projects"),
    goTo(SearchCommandId.GoMembers, "Members"),
    goTo(SearchCommandId.GoProfile, "Profile", searchOnly = true),
    goTo(SearchCommandId.GoWorkspaceSettings, "Workspace settings", searchOnly = true),
    goTo(SearchCommandId.GoNotificationSettings, "Notification settings", searchOnly = true),
    goTo(SearchCommandId.GoDeviceSettings, "Device settings", searchOnly = true),
    goTo(SearchCommandId.GoMembersAndRoles, "Workspace members and roles", searchOnly = true),
)

private fun projectPageCommands(projectId: String) = listOf(
    goTo(SearchCommandId.GoRecurring, "Recurring issues", searchOnly = true, projectId = projectId),
    goTo(SearchCommandId.GoEpics, "Epics", searchOnly = true, projectId = projectId),
)

private val BASE_CREATE_COMMANDS = listOf(
    SearchCommand(SearchCommandId.CreateIssue, SearchCommandGroup.Create, "Create issue", "Create issue", requiresWrite = true),
    SearchCommand(SearchCommandId.CreateProject, SearchCommandGroup.Create, "Create project", "Create project", requiresWrite = true),
    SearchCommand(SearchCommandId.ConnectAgent, SearchCommandGroup.Create, "Connect an agent", "Connect an agent", requiresWrite = true),
)

private val CREATE_EPIC_COMMAND = SearchCommand(
    SearchCommandId.CreateEpic,
    SearchCommandGroup.Create,
    "Create epic",
    "Create epic",
    requiresWrite = true,
)

private val ISSUE_COMMANDS = listOf(
    SearchCommand(SearchCommandId.EditTitle, SearchCommandGroup.Issue, "Edit title", "Edit title", requiresWrite = true),
    SearchCommand(SearchCommandId.AddSubIssue, SearchCommandGroup.Issue, "Add sub-issue", "Add sub-issue", requiresWrite = true),
    SearchCommand(SearchCommandId.DeleteIssue, SearchCommandGroup.Issue, "Delete issue", "Delete issue", requiresWrite = true, destructive = true),
)

/** The rows of "Waiting for you" that [query] keeps: each one only when its count is above zero, and then only if its label matches. */
private fun waitingRows(waiting: Waiting, q: String): List<WaitingRow> {
    val rows = buildList {
        if (waiting.decisions > 0) {
            add(WaitingRow(InboxSegment.Decisions, if (waiting.decisions == 1) "1 open decision" else "${waiting.decisions} open decisions"))
        }
        if (waiting.mentions > 0) {
            add(WaitingRow(InboxSegment.Mentions, if (waiting.mentions == 1) "1 unread mention" else "${waiting.mentions} unread mentions"))
        }
    }
    return rows.filter { q.isEmpty() || it.label.lowercase().contains(q) }
}

private val WHITESPACE = Regex("\\s+")

/**
 * The saved views that have every word of the query in their name, their project's name or its key. None before something
 * is typed. The views of the current project come first, then the others as the Projects group lists their projects.
 */
private fun viewRows(replica: Replica, meId: String, q: String, projectId: String?): List<ViewRow> {
    val words = q.split(WHITESPACE).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    // A stable sort: the other projects keep their order.
    return projectsPersonalFirst(replica, meId).sortedByDescending { it.id == projectId }.flatMap { project ->
        projectViews(replica, project.id)
            .filter { view ->
                val fields = listOf(view.name, project.name, project.key).map { it.lowercase() }
                words.all { word -> fields.any { word in it } }
            }
            .map { ViewRow(it, project) }
    }
}

fun searchResults(
    replica: Replica,
    meId: String,
    query: String,
    context: SearchContext = SearchContext(),
    waiting: Waiting = Waiting(),
): SearchOutput {
    val q = query.trim().lowercase()
    val issueOpen = !context.openIssueKey.isNullOrEmpty() && context.openIssueKey in replica.issues
    val effectiveProjectId = currentProjectId(replica, context)

    fun matches(cmd: SearchCommand): Boolean =
        q.isEmpty() || cmd.matchText.lowercase().contains(q) || cmd.label.lowercase().contains(q)

    val goTo = (PAGE_COMMANDS + effectiveProjectId?.let(::projectPageCommands).orEmpty())
        .filter { matches(it) && (q.isNotEmpty() || !it.searchOnly) }

    val createOffered = buildList {
        add(BASE_CREATE_COMMANDS[0])
        add(BASE_CREATE_COMMANDS[1])
        if (effectiveProjectId != null) add(CREATE_EPIC_COMMAND)
        add(BASE_CREATE_COMMANDS[2])
    }
    val create = createOffered.filter(::matches)

    val issueActions = if (issueOpen) ISSUE_COMMANDS.filter(::matches) else emptyList()

    val issues = issuesOf(replica)
        .filter { i ->
            q.isEmpty() ||
                i.key.lowercase().contains(q) ||
                i.title.lowercase().contains(q)
        }
        .sortedByDescending { it.updatedAt }
        .take(if (q.isEmpty()) RECENT_ISSUES_LIMIT else SEARCH_ISSUES_LIMIT)

    val projects = if (q.isEmpty()) {
        emptyList()
    } else {
        projectsPersonalFirst(replica, meId).filter { p ->
            p.name.lowercase().contains(q) || p.key.lowercase().contains(q)
        }
    }

    val members = if (q.isEmpty()) {
        emptyList()
    } else {
        (activeMembers(replica, "human") + activeMembers(replica, Member.KIND_AGENT)).filter { m ->
            m.name.lowercase().contains(q) || m.short.lowercase().contains(q)
        }
    }

    return SearchOutput(
        waiting = waitingRows(waiting, q),
        goTo = goTo,
        create = create,
        issueActions = issueActions,
        issues = issues,
        projects = projects,
        views = viewRows(replica, meId, q, effectiveProjectId),
        members = members,
    )
}

/** A recently opened item shown when the search field is empty. */
sealed interface RecentRef {
    val stableKey: String

    data class IssueRef(val key: String) : RecentRef {
        override val stableKey: String = "recent-issue-$key"
    }

    data class ProjectRef(val id: String) : RecentRef {
        override val stableKey: String = "recent-project-$id"
    }

    data class MemberRef(val id: String) : RecentRef {
        override val stableKey: String = "recent-member-$id"
    }
}

sealed interface ResolvedRecent {
    val stableKey: String

    data class IssueEntry(val issue: Issue) : ResolvedRecent {
        override val stableKey: String = "recent-issue-${issue.key}"
    }

    data class ProjectEntry(val project: Project) : ResolvedRecent {
        override val stableKey: String = "recent-project-${project.id}"
    }

    data class MemberEntry(val member: Member) : ResolvedRecent {
        override val stableKey: String = "recent-member-${member.id}"
    }
}

/** Keeps the most recently visited issues, projects, and members for Search's empty state. */
@Stable
class RecentItemsStore {
    var refs by mutableStateOf<List<RecentRef>>(emptyList())
        private set

    fun recordIssue(key: String) {
        if (key.isBlank()) return
        record(RecentRef.IssueRef(key))
    }

    fun recordProject(id: String) {
        if (id.isBlank() || id == "all") return
        record(RecentRef.ProjectRef(id))
    }

    fun recordMember(id: String) {
        if (id.isBlank()) return
        record(RecentRef.MemberRef(id))
    }

    private fun record(ref: RecentRef) {
        refs = (listOf(ref) + refs.filterNot { it == ref }).take(RECENT_ITEMS_LIMIT)
    }

    /** Resolves stored refs against [replica], dropping deleted/revoked entities. */
    fun resolve(replica: Replica): List<ResolvedRecent> = refs.mapNotNull { ref ->
        when (ref) {
            is RecentRef.IssueRef -> replica.issues[ref.key]?.let { ResolvedRecent.IssueEntry(it) }
            is RecentRef.ProjectRef -> replica.projects[ref.id]?.let { ResolvedRecent.ProjectEntry(it) }
            is RecentRef.MemberRef -> replica.members[ref.id]
                ?.takeIf { (it.revokedAt ?: 0L) == 0L }
                ?.let { ResolvedRecent.MemberEntry(it) }
        }
    }
}
