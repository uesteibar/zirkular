package com.uesteibar.zirkular.ui.setup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.session.getStartedKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** All that this phone keeps of the first steps. The rest is on the board. */
@Serializable
data class Kept(
    val way: Way? = null,
    /** The code of the line to send, and when it runs out. */
    val code: String? = null,
    val until: Long = 0,
    val sharedAt: Long? = null,
    /** They closed the steps after the last one. */
    val over: Boolean = false,
) {
    fun withoutCode() = copy(code = null, until = 0, sharedAt = null)
}

private const val PREFIX = "set-up:"

/** Names one person in one workspace of one server. */
fun setUpKey(key: ReplicaKey): String = getStartedKey(key)

/** The [Kept] of each person and workspace, by [setUpKey]. */
class KeptSteps(private val data: DataStore<Preferences>, private val scope: CoroutineScope) {
    private val kept = MutableStateFlow<Map<String, Kept>?>(null)

    /** Null until it is read from the phone. */
    val state: StateFlow<Map<String, Kept>?> = kept.asStateFlow()

    suspend fun load() {
        val saved = data.data.first().asMap().mapNotNull { (name, value) ->
            if (!name.name.startsWith(PREFIX)) return@mapNotNull null
            runCatching { ZkJson.decodeFromString(Kept.serializer(), value as String) }.getOrNull()?.let { name.name.removePrefix(PREFIX) to it }
        }
        kept.update { saved.toMap() + it.orEmpty() }
    }

    /** Changes part of the record. */
    fun keep(key: ReplicaKey, change: Kept.() -> Kept) {
        val name = setUpKey(key)
        kept.update { it.orEmpty() + (name to (it?.get(name) ?: Kept()).change()) }
        scope.launch { save(name) }
    }

    fun end(key: ReplicaKey) = keep(key) { Kept(over = true) }

    /** On sign-out: whoever uses this phone next must not find a code that lets an agent in. */
    suspend fun forgetCodes() {
        load()
        kept.update { all -> all?.mapValues { it.value.withoutCode() } }
        kept.value.orEmpty().keys.forEach { save(it) }
    }

    /** Writes what is newest by then, so that two writes in the wrong order do no harm. */
    private suspend fun save(name: String) {
        data.edit { prefs -> kept.value?.get(name)?.let { prefs[stringPreferencesKey(PREFIX + name)] = ZkJson.encodeToString(Kept.serializer(), it) } }
    }
}
