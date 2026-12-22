package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.uesteibar.zirkular.ui.inbox.ScopePage
import kotlinx.coroutines.flow.first

private const val SCOPE_PREFIX = "scope:"

private fun scopeKey(page: ScopePage) = stringSetPreferencesKey(SCOPE_PREFIX + page.wire)

/** The project ids picked on Decisions and on Mentions, kept on this phone. */
class ScopeStore(private val data: DataStore<Preferences>) {
    suspend fun loadAll(): Map<ScopePage, Set<String>> {
        val prefs = data.data.first()
        return ScopePage.entries.associateWith { prefs[scopeKey(it)].orEmpty() }
    }

    suspend fun save(page: ScopePage, ids: Set<String>) {
        data.edit { it[scopeKey(page)] = ids }
    }
}
