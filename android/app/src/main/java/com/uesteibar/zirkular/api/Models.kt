package com.uesteibar.zirkular.api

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

@Serializable
internal data class ErrorBody(val error: ErrorDetail)

@Serializable
internal data class ErrorDetail(val code: String = "", val message: String = "")
