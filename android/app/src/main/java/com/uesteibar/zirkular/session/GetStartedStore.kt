package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import kotlinx.coroutines.flow.first

private const val MARK_PREFIX = "get-started:"

/** Names one person in one workspace: the mark of Get started is theirs. */
fun getStartedKey(key: ReplicaKey): String = "${key.server}|${key.workspaceId.orEmpty()}|${key.memberId}"

/** Whether Get started was hidden or finished, kept on this phone. */
class GetStartedStore(private val data: DataStore<Preferences>) {
    /** The marks by [getStartedKey]. */
    suspend fun loadAll(): Map<String, GetStartedMark> = data.data.first().asMap().mapNotNull { (name, value) ->
        if (!name.name.startsWith(MARK_PREFIX)) return@mapNotNull null
        GetStartedMark.entries.firstOrNull { it.wire == value }?.let { name.name.removePrefix(MARK_PREFIX) to it }
    }.toMap()

    suspend fun save(key: ReplicaKey, mark: GetStartedMark) {
        data.edit { it[stringPreferencesKey(MARK_PREFIX + getStartedKey(key))] = mark.wire }
    }
}
