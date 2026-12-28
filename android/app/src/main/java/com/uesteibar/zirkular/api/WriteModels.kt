package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewDisplayPatch
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LanePatch
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.SetTo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/* Request and response types for the server's write routes (web/src/api.ts, src/api.rs). */

/** Common write response carrying the log events the server appended, and the thing it changed as it is now. */
@Serializable
data class Written(
    val events: List<LogEvent> = emptyList(),
    val issue: JsonObject? = null,
    val project: JsonObject? = null,
    val epic: JsonObject? = null,
)

@Serializable
data class CreatedIssue(val issue: Issue, val events: List<LogEvent> = emptyList())

/** The body of `POST /api/issues/{key}/move` that takes an issue to another project: `project` goes alone. */
@Serializable
data class MoveToProjectBody(val project: String)

@Serializable
data class MovedKey(val from: String, val to: String, val title: String = "")

@Serializable
data class LostEpic(val key: String, val id: String, val name: String)

@Serializable
data class LostAssignee(val key: String, val member: String)

@Serializable
data class LostRequest(val key: String, val id: String, val to: String, val title: String)

/** What a move leaves behind. */
@Serializable
data class MoveLosses(
    val epics: List<LostEpic> = emptyList(),
    val links: List<IssueLink> = emptyList(),
    val assignees: List<LostAssignee> = emptyList(),
    val requests: List<LostRequest> = emptyList(),
)

/** `GET /api/issues/{key}/move?project=`: the issues that go, the one asked for first, and what they lose. */
@Serializable
data class MovePreview(val issues: List<MovedKey> = emptyList(), val removed: MoveLosses = MoveLosses())

@Serializable
data class MovedToProject(val issue: Issue, val moved: MovePreview, val events: List<LogEvent> = emptyList())

@Serializable
data class CreatedProject(val project: Project, val events: List<LogEvent> = emptyList())

@Serializable
data class CreatedEpic(val epic: Epic, val events: List<LogEvent> = emptyList())

/** What each write of a saved view answers, but its delete: the view as it is now. */
@Serializable
data class WrittenView(val view: SavedView, val events: List<LogEvent> = emptyList())

@Serializable
data class UploadedFile(val file: IssueFile, val events: List<LogEvent> = emptyList())

/** What `POST /api/files` answers: a file that waits for its issue, so it has no issue key and no comment. */
@Serializable
data class UploadedPending(val file: PendingFileInfo, val events: List<LogEvent> = emptyList())

@Serializable
data class PendingFileInfo(
    val id: String,
    val name: String,
    val size: Long,
    val type: String,
    val sha256: String,
    val by: String,
    val at: Long,
) {
    /** The shape the editor's upload expects; the empty key says no issue holds it yet. */
    fun asFile() = IssueFile(id, NO_ISSUE, null, name, size, type, sha256, by, at)

    companion object {
        const val NO_ISSUE = ""
    }
}

@Serializable
data class ChangedRequest(
    val request: AgentRequest,
    val events: List<LogEvent> = emptyList(),
    /** For an answer sent with `?hold=1`: when the server writes it, by the server's clock. */
    @SerialName("held_until") val heldUntil: Long? = null,
)

@Serializable
data class ChangedMember(val member: Member, val events: List<LogEvent> = emptyList())

/** Short-lived URL for one sandboxed HTML demo (`POST /api/attachments/{id}/ticket`). */
@Serializable
data class DemoTicket(
    val url: String,
    @SerialName("expires_at") val expiresAt: Long,
)

/** One event that reached a member's Inbox: a comment mention/reply or a description mention. */
@Serializable
data class InboxNotice(
    val seq: Long,
    val at: Long,
    val actor: String,
    val kind: String,
    @SerialName("comment_id") val commentId: String? = null,
)

/** One issue in a member's Mentions inbox (`GET /api/me/inbox`). */
@Serializable
data class InboxRow(
    @SerialName("issue_key") val issueKey: String,
    val latest: InboxNotice,
    val text: String = "",
    val count: Int = 1,
    val unread: Boolean = false,
    @SerialName("read_through") val readThrough: Long = 0,
    @SerialName("archived_through") val archivedThrough: Long = 0,
    val notifications: List<InboxNotice> = emptyList(),
)

/** Marks written on one issue in `POST /api/me/inbox/marks`. */
@Serializable
data class InboxMark(
    @SerialName("issue_key") val issueKey: String,
    @SerialName("read_through") val readThrough: Long,
    @SerialName("archived_through") val archivedThrough: Long,
)

@Serializable
data class InboxRowsBody(val rows: List<InboxRow> = emptyList())

@Serializable
data class MarkedInbox(val rows: List<InboxRow> = emptyList(), val events: List<LogEvent> = emptyList())

@Serializable
internal data class MarkInboxBody(val marks: List<InboxMark>)

/** One-time code for an agent (`POST /api/connect-codes`). */
@Serializable
data class ConnectCode(
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
)

/** One-time human invite (`POST /api/invites`). */
@Serializable
data class CreatedInvite(
    val url: String,
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
)

/** One-time pairing code for another phone (`POST /api/devices/pairing-codes`). */
@Serializable
data class PairingCode(
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
    val url: String,
)

@Serializable
internal data class DevicesBody(val devices: List<Device> = emptyList())

/**
 * Body of `PATCH /api/members/{id}`.
 * `avatarImage = SetTo(null)` writes an explicit JSON `null` to clear the picture.
 */
data class MemberPatch(
    val avatarImage: SetTo? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        avatarImage?.let { put("avatar_image", it.value?.let(::JsonPrimitive) ?: JsonNull) }
    }
}

/** Wire names of link relations accepted by `PATCH /api/issues/{key}` (`add_links` / `remove_links`). */
object LinkRelation {
    const val BLOCKS = "blocks"
    const val BLOCKED_BY = "blocked_by"
    const val RELATES = "relates"
    const val DUPLICATE_OF = "duplicate_of"
    const val PARENT = "parent"
    const val SUB_ISSUE = "sub_issue"
}

@Serializable
data class LinkArg(val relation: String, val key: String)

data class PullRequestsPatch(
    val add: List<String> = emptyList(),
    val remove: List<String> = emptyList(),
)

/**
 * Body of `PATCH /api/issues/{key}`.
 * Clearable fields use [SetTo]: `null` omits the field from the JSON object, while `SetTo(null)`
 * writes an explicit JSON `null` to clear the field on the server (working around `explicitNulls = false`).
 */
data class IssuePatch(
    val title: String? = null,
    val description: String? = null,
    val status: String? = null,
    val assigneeId: SetTo? = null,
    val epicId: SetTo? = null,
    /** `due_date` without a time in the patch keeps the time the issue has; clearing it clears the time and the zone too. */
    val dueDate: SetTo? = null,
    val dueTime: SetTo? = null,
    val dueTz: SetTo? = null,
    val complexity: SetTo? = null,
    /** Labels to put on and to take off, by name: the others stay. */
    val addLabels: List<String>? = null,
    val removeLabels: List<String>? = null,
    val pullRequests: PullRequestsPatch? = null,
    val addLinks: List<LinkArg>? = null,
    val removeLinks: List<LinkArg>? = null,
    val closeSubIssues: Boolean? = null,
    val note: String? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        title?.let { put("title", it) }
        description?.let { put("description", it) }
        status?.let { put("status", it) }
        assigneeId?.let { put("assignee_id", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        epicId?.let { put("epic_id", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        dueDate?.let { put("due_date", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        dueTime?.let { put("due_time", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        dueTz?.let { put("due_tz", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        complexity?.let { put("complexity", it.value?.let(::JsonPrimitive) ?: JsonNull) }
        addLabels?.let { list -> put("add_labels", JsonArray(list.map(::JsonPrimitive))) }
        removeLabels?.let { list -> put("remove_labels", JsonArray(list.map(::JsonPrimitive))) }
        pullRequests?.let { pr ->
            put("pull_requests", buildJsonObject {
                if (pr.add.isNotEmpty()) put("add", JsonArray(pr.add.map(::JsonPrimitive)))
                if (pr.remove.isNotEmpty()) put("remove", JsonArray(pr.remove.map(::JsonPrimitive)))
            })
        }
        addLinks?.let { links ->
            put("add_links", buildJsonArray {
                links.forEach { link ->
                    add(buildJsonObject {
                        put("relation", link.relation)
                        put("key", link.key)
                    })
                }
            })
        }
        removeLinks?.let { links ->
            put("remove_links", buildJsonArray {
                links.forEach { link ->
                    add(buildJsonObject {
                        put("relation", link.relation)
                        put("key", link.key)
                    })
                }
            })
        }
        closeSubIssues?.let { put("close_sub_issues", it) }
        note?.let { put("note", it) }
    }
}

fun LanePatch.toIssuePatch(): IssuePatch = IssuePatch(epicId = epicId, assigneeId = assigneeId)

/** Body of `POST /api/issues`. */
@Serializable
data class NewIssue(
    @SerialName("project_id") val projectId: String,
    val title: String,
    val description: String? = null,
    val status: String? = null,
    @SerialName("assignee_id") val assigneeId: String? = null,
    @SerialName("epic_id") val epicId: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("due_time") val dueTime: String? = null,
    @SerialName("due_tz") val dueTz: String? = null,
    val complexity: String? = null,
    val labels: List<String>? = null,
    val files: List<String>? = null,
    /** What it waits for, and from whom: with `waiting` alone, and then needed (law 22). */
    val note: String? = null,
)

/** Body of `POST /api/requests/{id}/answer`. */
@Serializable
data class AnswerDraft(
    val values: JsonObject = JsonObject(emptyMap()),
    val words: String? = null,
)

/** Wire outcomes for `POST /api/requests/{id}/resolve`. */
object ResolveOutcome {
    const val ANSWERED_ELSEWHERE = "answered_elsewhere"
    const val WITHDRAWN = "withdrawn"
}

/** Body of `POST /api/requests/{id}/resolve`. */
@Serializable
data class ResolveRequestBody(
    val outcome: String,
    val answer: AnswerDraft? = null,
    val note: String? = null,
)

/** Body of `PATCH /api/epics/{id}`. */
@Serializable
data class EpicPatch(
    val name: String? = null,
    val description: String? = null,
    val archived: Boolean? = null,
)

/** Body of `PATCH /api/views/{id}`: what it leaves out stays. `before` or `after` is the view it lands next to. */
@Serializable
data class ViewPatch(
    val name: String? = null,
    val filters: List<ViewFilter>? = null,
    val display: ViewDisplayPatch? = null,
    val before: String? = null,
    val after: String? = null,
)

/** Body of `PATCH /api/projects/{id}`. */
@Serializable
data class ProjectPatch(
    val name: String? = null,
    val icon: String? = null,
    @SerialName("agent_access") val agentAccess: String? = null,
    val agents: List<String>? = null,
    val invite: List<String>? = null,
    val remove: List<String>? = null,
)

@Serializable
internal data class CommentBody(
    val body: String,
    val attachments: List<String>? = null,
    @SerialName("reply_to") val replyTo: String? = null,
)

@Serializable
internal data class CreateProjectBody(val name: String, val key: String)

@Serializable
internal data class CreateEpicBody(val name: String, val description: String? = null)

@Serializable
internal data class CreateViewBody(val name: String, val filters: List<ViewFilter>, val display: ViewDisplay)

@Serializable
internal data class CreateLabelBody(val name: String)

@Serializable
internal data class TransferBody(val to: String)

@Serializable
internal data class WorkspaceBody(val name: String, val slug: String)

@Serializable
internal data class WorkspaceRoleBody(val role: String)

@Serializable
internal data class ChangedWorkspace(val workspace: Workspace)

@Serializable
internal data class SignupState(val open: Boolean = false)

@Serializable
internal data class SignupBody(val name: String, val email: String, val password: String)

/** The new account's own workspace, by its slug. */
@Serializable
internal data class SignedUp(val workspace: String)
