package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** How long the server can still restore a deleted workspace. */
private const val RESTORE_MS = 10 * 60_000L

/** A workspace the member deleted on this phone, [at] this clock's milliseconds. */
@Serializable
data class DeletedWorkspace(val slug: String, val name: String, val at: Long) {
    val restorableUntil: Long get() = at + RESTORE_MS
}

/**
 * What the phone keeps between launches: where, the device token, who it signs in as, the
 * workspaces they are in, in which order those were last opened, and the one deleted last.
 */
@Serializable
data class StoredSession(
    val server: String,
    val token: String,
    val member: Member,
    val workspaces: List<Workspace> = emptyList(),
    /** Ids of the workspaces opened on this phone, the open one first. Ids, because a slug can change. */
    val recent: List<String> = emptyList(),
    val deleted: DeletedWorkspace? = null,
) {
    /** The workspace that is open: null only until the server has said which there are. */
    val workspace: Workspace? get() = byLastUse.firstOrNull()

    /** The open workspace, then the others by last use, then those never opened here. */
    val byLastUse: List<Workspace>
        get() = recent.mapNotNull { id -> workspaces.find { it.id == id } } + workspaces.filter { it.id !in recent }

    val credentials: Credentials get() = Credentials(server, token, workspace?.slug)

    /** The same phone after the server said where its member is: a workspace that is gone cannot stay open. */
    fun inWorkspaces(list: List<Workspace>): StoredSession {
        if (list.isEmpty()) return copy(workspaces = list)
        val left = recent.filter { id -> list.any { it.id == id } }
        return copy(workspaces = list, recent = left.ifEmpty { listOf(list.first().id) })
    }

    fun opening(workspace: Workspace): StoredSession = copy(recent = listOf(workspace.id) + (recent - workspace.id))

    /** The workspace deleted last, while the server can still restore it and nobody has. */
    fun restorable(now: Long): DeletedWorkspace? =
        deleted?.takeIf { gone -> now < gone.restorableUntil && workspaces.none { it.slug == gone.slug } }

    override fun toString() = "StoredSession(server=$server, token=…, member=${member.id}, workspace=${workspace?.slug})"
}

/**
 * The signed-in session, sealed by a [SecretBox] before it reaches DataStore, so neither the
 * server address nor the token is readable on disk. A session that no longer opens (the
 * Keystore key was lost, or the bytes changed) is dropped: the phone asks to connect again.
 */
class SessionStore(private val data: DataStore<Preferences>, private val box: SecretBox) {
    suspend fun load(): StoredSession? {
        val sealed = data.data.first()[SESSION] ?: return null
        return runCatching { ZkJson.decodeFromString(StoredSession.serializer(), box.open(sealed)) }
            .getOrElse {
                clear()
                null
            }
    }

    suspend fun save(session: StoredSession) {
        val sealed = box.seal(ZkJson.encodeToString(StoredSession.serializer(), session))
        data.edit { it[SESSION] = sealed }
    }

    suspend fun clear() {
        data.edit { it.remove(SESSION) }
    }

    /** The workspaces an account last opened on this phone, latest first. They outlive a sign-out. */
    suspend fun loadRecent(server: String, memberId: String): List<String> = recents()[account(server, memberId)].orEmpty()

    suspend fun saveRecent(session: StoredSession) {
        val all = recents() + (account(session.server, session.member.id) to session.recent)
        val sealed = box.seal(ZkJson.encodeToString(RECENTS, all))
        data.edit { it[RECENT] = sealed }
    }

    private suspend fun recents(): Map<String, List<String>> {
        val sealed = data.data.first()[RECENT] ?: return emptyMap()
        return runCatching { ZkJson.decodeFromString(RECENTS, box.open(sealed)) }.getOrDefault(emptyMap())
    }

    private fun account(server: String, memberId: String) = "$server|$memberId"

    private companion object {
        val SESSION = stringPreferencesKey("session")
        val RECENT = stringPreferencesKey("recent_workspaces")
        val RECENTS = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    }
}
