package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/*
 * The read model, as the web holds it (web/src/replica/types.ts). Field names on the wire are the
 * server's; a field the web marks optional is nullable here, and null and absent mean the same.
 */

/** Which agents can use a project: every one, or only those it lists. */
object AgentAccess {
    const val ALL = "all"
    const val SELECTED = "selected"
}

@Serializable
data class Project(
    val id: String,
    val key: String,
    val name: String,
    @SerialName("next_number") val nextNumber: Long,
    @SerialName("created_at") val createdAt: Long,
    /** Set on a personal project: its owner, the only human who can see it. */
    @SerialName("owner_id") val ownerId: String? = null,
    @SerialName("agent_access") val agentAccess: String? = null,
    /** With `selected`: the agents let in, in the order they came. */
    val agents: List<String>? = null,
    /** A shared project's icon, by name. */
    val icon: String? = null,
)

@Serializable
data class Epic(
    val id: String,
    @SerialName("project_id") val projectId: String,
    val name: String,
    val description: String = "",
    @SerialName("created_at") val createdAt: Long,
    /** Hidden from lists and pickers; its issues stay in it. */
    val archived: Boolean = false,
)

/** Who handles an issue now. The server's `stale` is not kept: it is worked out from `expiresAt`. */
@Serializable
data class Claim(
    val member: String,
    val session: String,
    val label: String? = null,
    val url: String? = null,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("renewed_at") val renewedAt: Long,
)

@Serializable
data class Issue(
    val key: String,
    @SerialName("project_id") val projectId: String,
    val number: Long,
    @SerialName("epic_id") val epicId: String? = null,
    val title: String,
    /** Markdown. */
    val description: String = "",
    /** A wire name of [com.uesteibar.zirkular.model.IssueStatus]; kept as text so a status this build does not know still reads. */
    val status: String,
    @SerialName("assignee_id") val assigneeId: String? = null,
    /** A calendar day, `YYYY-MM-DD`. With a [dueTime], the day in [dueTz]. */
    @SerialName("due_date") val dueDate: String? = null,
    /** `HH:MM` in [dueTz]. These three are all set or all unset. */
    @SerialName("due_time") val dueTime: String? = null,
    /** An IANA zone name. */
    @SerialName("due_tz") val dueTz: String? = null,
    /** The moment the day, time and zone make (ms). */
    @SerialName("due_at") val dueAt: Long? = null,
    val complexity: String? = null,
    val labels: List<String> = emptyList(),
    @SerialName("pull_requests") val pullRequests: List<String> = emptyList(),
    /** Fractional index: plain string comparison orders issues inside one status. */
    val rank: String,
    @SerialName("creator_id") val creatorId: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("paused_by") val pausedBy: String? = null,
    @SerialName("paused_at") val pausedAt: Long? = null,
    val claim: Claim? = null,
    /** Set on a copy: the recurrence that made it. */
    @SerialName("recurrence_id") val recurrenceId: String? = null,
    /** Set on a copy: the period it stands for (ms). */
    @SerialName("occurrence_at") val occurrenceAt: Long? = null,
)

/** The fields each copy of a recurrence gets. */
@Serializable
data class RecurrenceTemplate(
    val title: String,
    /** Markdown. */
    val description: String = "",
    val labels: List<String> = emptyList(),
    @SerialName("assignee_id") val assigneeId: String? = null,
    @SerialName("epic_id") val epicId: String? = null,
    val complexity: String? = null,
)

/** A recurring issue as the replica keeps it: its definition, without what the server computes when it reads. */
@Serializable
data class Recurrence(
    val id: String,
    @SerialName("project_id") val projectId: String,
    /** As the member wrote it, kept for editing. */
    val text: String,
    val rule: String,
    /** `rrule` (English is read into one) or `cron`. */
    @SerialName("rule_kind") val ruleKind: String,
    /** The rule in plain English, as the server reads it. Clients never build it. */
    val sentence: String,
    /** An IANA time zone name. */
    val tz: String,
    @SerialName("starts_at") val startsAt: Long,
    val template: RecurrenceTemplate,
    val paused: Boolean = false,
    @SerialName("maker_id") val makerId: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
)

/**
 * What an answer says. `values` holds one typed value per answer block, keyed by block id; it stays
 * as the server wrote it, so nothing of it is lost on the way to the Inbox.
 */
@Serializable
data class Answer(
    val values: JsonObject? = null,
    val words: String? = null,
    /** `elsewhere`: the asker recorded an answer the human gave outside Zirkular. */
    val via: String? = null,
    val where: String? = null,
    val at: Long,
    val by: String,
) {
    companion object {
        const val VIA_ELSEWHERE = "elsewhere"
    }
}

/** A request its asker closed without an answer. */
@Serializable
data class Withdrawal(val reason: String? = null, val at: Long, val by: String)

private val NO_BLOCKS = JsonArray(emptyList())

/** One decision an agent asks a human for. `blocks` and `app` stay as the server wrote them. */
@Serializable
data class AgentRequest(
    val id: String,
    @SerialName("issue_key") val issueKey: String,
    val from: String,
    val to: String,
    val title: String,
    val app: JsonObject? = null,
    val blocks: JsonArray = NO_BLOCKS,
    val state: String,
    val answer: Answer? = null,
    val withdrawal: Withdrawal? = null,
    @SerialName("created_at") val createdAt: Long,
) {
    companion object {
        const val PENDING = "pending"
        const val ANSWERED = "answered"
        const val WITHDRAWN = "withdrawn"
    }
}

/** One row of the append-only log. A local (not yet confirmed) one has [LOCAL_SEQ]. */
@Serializable
data class LogEvent(
    val seq: Long,
    val at: Long,
    val actor: String,
    val kind: String,
    @SerialName("issue_key") val issueKey: String? = null,
    val payload: JsonElement = JsonNull,
    /** The slug, as it is now, of the workspace it happened in; null for what is about an account. */
    val workspace: String? = null,
) {
    /** The payload as an object: empty when the event carries none. */
    val fields: JsonObject get() = payload as? JsonObject ?: NO_FIELDS
}

private val NO_FIELDS = JsonObject(emptyMap())

/** How two issues are linked: `from <kind> to`. */
@Serializable
data class IssueLink(val kind: String, val from: String, val to: String)

/** `from`'s description (no `commentId`) or one of its comments names the issue `to`. */
@Serializable
data class Mention(
    val from: String,
    val to: String,
    @SerialName("comment_id") val commentId: String? = null,
    val actor: String,
    val at: Long,
)

/** A file attached to an issue: metadata only. `commentId` is set once a comment has taken the file. */
@Serializable
data class IssueFile(
    val id: String,
    @SerialName("issue_key") val issueKey: String,
    @SerialName("comment_id") val commentId: String? = null,
    val name: String,
    val size: Long,
    val type: String,
    val sha256: String,
    val by: String,
    val at: Long,
)

/**
 * A comment. The web reads comments from an issue's history, fetched when the issue opens; the phone
 * keeps the ones the snapshot brings, so an issue shows its comments offline.
 */
@Serializable
data class Comment(
    val id: String,
    @SerialName("issue_key") val issueKey: String,
    @SerialName("author_id") val authorId: String,
    val body: String,
    val mentions: List<String> = emptyList(),
    @SerialName("reply_to") val replyTo: String? = null,
    @SerialName("reply_to_author") val replyToAuthor: String? = null,
    val at: Long,
    /** Written here and not yet confirmed by the server. */
    val local: Boolean = false,
)

/** The whole read model at one point of the log. */
@Serializable
data class Replica(
    /** The seq of the last event applied. */
    val seq: Long = 0,
    val members: Map<String, Member> = emptyMap(),
    val projects: Map<String, Project> = emptyMap(),
    val epics: Map<String, Epic> = emptyMap(),
    val labels: List<String> = emptyList(),
    val issues: Map<String, Issue> = emptyMap(),
    val requests: Map<String, AgentRequest> = emptyMap(),
    val links: List<IssueLink> = emptyList(),
    val mentions: List<Mention> = emptyList(),
    val files: Map<String, IssueFile> = emptyMap(),
    /** What happened to each issue, oldest first, reorders left out. Filled as issues are opened and as events arrive. */
    val history: Map<String, List<LogEvent>> = emptyMap(),
    /** Each issue's comments, oldest first. Not in the web replica. */
    val comments: Map<String, List<Comment>> = emptyMap(),
    /** Recurring issues, by id. Those of a deleted project stay until a snapshot; selectors leave them out. */
    val recurrences: Map<String, Recurrence> = emptyMap(),
    /** The saved views of every project, by id. */
    val views: Map<String, SavedView> = emptyMap(),
) {
    companion object {
        val EMPTY = Replica()
    }
}

/** What `GET /api/snapshot` answers. */
@Serializable
data class Snapshot(
    val seq: Long,
    val members: List<Member> = emptyList(),
    val projects: List<Project> = emptyList(),
    val epics: List<Epic> = emptyList(),
    val labels: List<String> = emptyList(),
    val issues: List<Issue> = emptyList(),
    val requests: List<AgentRequest> = emptyList(),
    val links: List<IssueLink> = emptyList(),
    val mentions: List<Mention> = emptyList(),
    val files: List<IssueFile> = emptyList(),
    val comments: List<Comment> = emptyList(),
    /** Absent from a server that predates recurring issues. Read-time fields (`next_at`…) are dropped on decode. */
    val recurrences: List<Recurrence> = emptyList(),
    /** Absent from a server that predates saved views. */
    val views: List<SavedView> = emptyList(),
    /** The workspaces the reader is in, all of them even when the snapshot is of one. */
    val workspaces: List<Workspace> = emptyList(),
    /** The labels with where each belongs. Absent from a server that predates workspaces: [labels] says it then. */
    @SerialName("workspace_labels") val workspaceLabels: List<WorkspaceLabel>? = null,
)

/** A label belongs to one workspace: two may have the same name. */
@Serializable
data class WorkspaceLabel(val name: String, val workspace: String)
