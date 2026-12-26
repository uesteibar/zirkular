package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Comment
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.LogEvent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A member as `GET /api/me` returns it (src/model.rs `Member`). */
@Serializable
data class Member(
    val id: String,
    val kind: String,
    val name: String,
    val short: String,
    /** Initials for a human, a glyph name for an agent. */
    val avatar: String,
    /** A picture as a `data:` URI, when there is one. */
    @SerialName("avatar_image") val avatarImage: String? = null,
    val email: String? = null,
    val role: String? = null,
    /** Agents only: the member who made its connect code. Null when nobody knows. */
    @SerialName("connected_by") val connectedBy: String? = null,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("revoked_at") val revokedAt: Long? = null,
) {
    val isAgent: Boolean get() = kind == KIND_AGENT

    companion object {
        const val KIND_HUMAN = "human"
        const val KIND_AGENT = "agent"
    }
}

/** A device that holds a token for its member. */
@Serializable
data class Device(
    val id: String,
    val name: String,
    val platform: String,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
    val current: Boolean = false,
    /** Whether this device gets pushes. */
    val push: Boolean = false,
)

/** What a member may do in a workspace (src/model.rs `WorkspaceRole`). */
object WorkspaceRole {
    const val OWNER = "owner"
    const val MEMBER = "member"
}

/** A workspace the signed-in member is in (src/model.rs `MyWorkspace`). */
@Serializable
data class Workspace(
    val id: String,
    val slug: String,
    val name: String,
    /** The signed-in member's own role in it. */
    val role: String = WorkspaceRole.MEMBER,
    /** The member ids of its owners; everyone else in it is a plain member. */
    val owners: List<String> = emptyList(),
    /** Its picture, a `data:` URI; null shows the first letter of its name. */
    @SerialName("avatar_image") val avatarImage: String? = null,
) {
    val isOwned: Boolean get() = role == WorkspaceRole.OWNER

    fun roleOf(memberId: String): String = if (memberId in owners) WorkspaceRole.OWNER else WorkspaceRole.MEMBER
}

/** How much waits for the member in one workspace (`GET /api/me/workspaces`). */
@Serializable
data class WorkspaceWaiting(
    val slug: String,
    val name: String,
    val role: String,
    val unread: Int = 0,
    val pending: Int = 0,
) {
    /** A request that waits and a mention are never counted twice, so both make the number to show. */
    val count: Int get() = unread + pending
}

/** Who the device signs in as and where they are (`GET /api/me`). */
data class Me(val member: Member, val workspaces: List<Workspace>)

@Serializable
internal data class MyWorkspacesBody(val workspaces: List<Workspace> = emptyList())

/**
 * Where a device talks to, the token it shows, and the slug of the workspace a call is about.
 * No workspace means the server is not asked for one. The token never prints.
 */
data class Credentials(val server: String, val token: String, val workspace: String? = null) {
    /** For a call about the account: the server refuses any call that names a workspace the member has left. */
    val account: Credentials get() = copy(workspace = null)

    fun isSameDevice(other: Credentials): Boolean = account == other.account

    override fun toString() = "Credentials(server=$server, token=…, workspace=$workspace)"
}

/** What pairing or a password sign-in gives the phone. */
data class DeviceSession(val credentials: Credentials, val device: Device, val member: Member)

@Serializable
internal data class SessionBody(val token: String, val device: Device, val member: Member) {
    override fun toString() = "SessionBody(device=$device, member=$member)"
}

@Serializable
internal data class PairBody(val code: String, val name: String, val platform: String)

@Serializable
internal data class LoginBody(val email: String, val password: String, val name: String, val platform: String) {
    override fun toString() = "LoginBody(email=$email, name=$name, platform=$platform)"
}

/** What `GET /api/issues/{key}` returns: the issue, its comments, requests, attachments and history. */
@Serializable
data class IssueDetail(
    val issue: Issue,
    val comments: List<Comment> = emptyList(),
    val attachments: List<IssueFile> = emptyList(),
    val requests: List<AgentRequest> = emptyList(),
    val history: List<LogEvent> = emptyList(),
)

@Serializable
internal data class ErrorBody(val error: ErrorDetail)

@Serializable
internal data class ErrorDetail(val code: String = "", val message: String = "")
