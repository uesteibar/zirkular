package com.uesteibar.zirkular.pulse

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.ReplicaKey
import kotlinx.coroutines.flow.first

private const val PULSE_PREFIX = "pulse:"

private fun picksKey(key: ReplicaKey) = stringPreferencesKey("$PULSE_PREFIX${key.server}|${key.memberId}|${key.workspaceId.orEmpty()}")

/** The period, projects and members picked on the Pulse of each workspace, kept on this phone. */
class PulsePicksStore(private val data: DataStore<Preferences>) {
    suspend fun load(key: ReplicaKey): PulsePicks = readPicks(data.data.first()[picksKey(key)])

    suspend fun save(key: ReplicaKey, picks: PulsePicks) {
        data.edit { it[picksKey(key)] = ZkJson.encodeToString(PulsePicks.serializer(), picks) }
    }
}
