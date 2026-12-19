package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/** What the phone keeps between launches: where, the device token, and who it signs in as. */
@Serializable
data class StoredSession(val server: String, val token: String, val member: Member) {
    val credentials: Credentials get() = Credentials(server, token)
    override fun toString() = "StoredSession(server=$server, token=…, member=${member.id})"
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

    private companion object {
        val SESSION = stringPreferencesKey("session")
    }
}
