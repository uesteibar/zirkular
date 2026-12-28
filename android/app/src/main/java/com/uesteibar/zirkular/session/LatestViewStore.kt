package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.shell.LatestView
import kotlinx.coroutines.flow.first

private const val VIEW_PREFIX = "latest_view:"

/** The workspace by its id, so that a new slug keeps its view. */
fun latestViewKey(key: ReplicaKey): String = "${key.server}|${key.workspaceId}|${key.memberId}"

/** The view each workspace was on last, kept on this phone until it signs out. */
class LatestViewStore(private val data: DataStore<Preferences>) {
    /** Every view kept, by [latestViewKey]. One this build cannot read is left out. */
    suspend fun loadAll(): Map<String, LatestView> = data.data.first().asMap().mapNotNull { (name, value) ->
        if (!name.name.startsWith(VIEW_PREFIX) || value !is String) return@mapNotNull null
        runCatching { ZkJson.decodeFromString(LatestView.serializer(), value) }.getOrNull()
            ?.let { name.name.removePrefix(VIEW_PREFIX) to it }
    }.toMap()

    suspend fun save(key: ReplicaKey, view: LatestView) {
        data.edit { it[stringPreferencesKey(VIEW_PREFIX + latestViewKey(key))] = ZkJson.encodeToString(LatestView.serializer(), view) }
    }

    suspend fun clear() {
        data.edit { prefs -> prefs.asMap().keys.filter { it.name.startsWith(VIEW_PREFIX) }.forEach { prefs.remove(it) } }
    }
}
