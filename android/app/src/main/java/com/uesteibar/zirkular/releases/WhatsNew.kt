package com.uesteibar.zirkular.releases

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The releases in this APK, and the newest one that was [seen] on this phone, whoever is signed in. */
data class SeenReleases(val releases: List<Release>, val seen: String?) {
    val news: News get() = newsOf(releases, seen)
}

/** What an update of the app brought, until it is seen. */
class WhatsNew(private val data: DataStore<Preferences>, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<SeenReleases?>(null)

    /** Null until read from the phone. */
    val state: StateFlow<SeenReleases?> = _state.asStateFlow()

    suspend fun start(releases: List<Release>) {
        _state.value = SeenReleases(releases, data.data.first()[SEEN])
    }

    /** All that is there counts as seen: the list was opened, the card dismissed, or someone signed in here. */
    fun markAllSeen(): Job = scope.launch {
        val newest = state.filterNotNull().first().releases.firstOrNull()?.version ?: return@launch
        _state.update { it?.copy(seen = newest) }
        data.edit { it[SEEN] = newest }
    }

    private companion object {
        val SEEN = stringPreferencesKey("whats_new_seen")
    }
}
