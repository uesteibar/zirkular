package com.uesteibar.zirkular.push

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.session.SecretBox
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * Push, as set up on this phone. Present once it is turned on; [endpoint] is null until the relay
 * and the server have both accepted it. [boundTo] says which device token the server's copy belongs to,
 * so pairing again registers again.
 */
data class PushState(val keys: PushKeys, val endpoint: String?, val boundTo: String?)

@Serializable
private data class StoredPush(val keys: String, val endpoint: String? = null, val boundTo: String? = null)

/**
 * The push keys, sealed by a [SecretBox] (the Keystore's AES key) before they reach DataStore, so the private
 * key is not readable on disk. Wiping on sign-out removes the keys but keeps the two plain flags: the permission
 * card is shown once per install, and a refused permission is remembered.
 */
class PushStore(private val data: DataStore<Preferences>, private val box: SecretBox) {
    suspend fun load(): PushState? {
        val sealed = data.data.first()[STATE] ?: return null
        return runCatching {
            val s = ZkJson.decodeFromString(StoredPush.serializer(), box.open(sealed))
            PushState(PushKeys.fromJson(s.keys), s.endpoint, s.boundTo)
        }.getOrElse {
            wipe()
            null
        }
    }

    suspend fun save(state: PushState) {
        val text = ZkJson.encodeToString(StoredPush.serializer(), StoredPush(state.keys.toJson(), state.endpoint, state.boundTo))
        val sealed = box.seal(text)
        data.edit { it[STATE] = sealed }
    }

    suspend fun wipe() {
        data.edit { it.remove(STATE) }
    }

    suspend fun cardShown(): Boolean = data.data.first()[CARD_SHOWN] ?: false

    suspend fun markCardShown() {
        data.edit { it[CARD_SHOWN] = true }
    }

    suspend fun permissionRefused(): Boolean = data.data.first()[PERMISSION_REFUSED] ?: false

    suspend fun setPermissionRefused(refused: Boolean) {
        data.edit { it[PERMISSION_REFUSED] = refused }
    }

    private companion object {
        val STATE = stringPreferencesKey("state")
        val CARD_SHOWN = booleanPreferencesKey("card_shown")
        val PERMISSION_REFUSED = booleanPreferencesKey("permission_refused")
    }
}
