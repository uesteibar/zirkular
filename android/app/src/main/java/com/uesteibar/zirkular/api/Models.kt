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
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("revoked_at") val revokedAt: Long? = null,
) {
    val isAgent: Boolean get() = kind == KIND_AGENT

    companion object {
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

/** Where a device talks to and the token it shows. The token never prints. */
data class Credentials(val server: String, val token: String) {
    override fun toString() = "Credentials(server=$server, token=…)"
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
