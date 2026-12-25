package com.uesteibar.zirkular.ui.drafts

import android.content.SharedPreferences
import androidx.core.content.edit
import com.uesteibar.zirkular.replica.ReplicaKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the drafts are written. They stay on this device. */
interface DraftDisk {
    fun read(key: String): String?

    /** A null [value] takes the entry away. */
    fun write(key: String, value: String?)

    fun keys(): Set<String>
}

/** [DraftDisk] on the app's own preferences. */
class PrefsDraftDisk(private val prefs: SharedPreferences) : DraftDisk {
    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String?) = prefs.edit {
        if (value == null) remove(key) else putString(key, value)
    }

    override fun keys(): Set<String> = prefs.all.keys
}

/** One box of one member in one workspace. */
@Serializable
private data class BoxKey(val owner: ReplicaKey, val box: String)

/** A disk that fails loses a draft, never the app. */
class DraftStore(private val disk: DraftDisk) {
    /** Moves on at a sign-out: a slot taken before it writes nothing any more, so a send that ends late leaves no trace. */
    private var generation = 0

    @Synchronized
    fun slot(owner: ReplicaKey, box: String) =
        DraftSlot(this, generation, Json.encodeToString(BoxKey.serializer(), BoxKey(owner, box)))

    /** Sign-out and a 401: nothing stays on the phone. */
    @Synchronized
    fun clear() {
        generation++
        keys().forEach { put(it, null) }
    }

    /** Signed in as [owner]: what another member or server left goes. */
    @Synchronized
    fun keepOnly(owner: ReplicaKey) {
        keys().filterNot { key ->
            val kept = runCatching { Json.decodeFromString(BoxKey.serializer(), key).owner }.getOrNull()
            kept?.server == owner.server && kept.memberId == owner.memberId
        }.forEach { put(it, null) }
    }

    @Synchronized
    internal fun isLive(taken: Int): Boolean = taken == generation

    internal fun read(key: String): String? = runCatching { disk.read(key) }.getOrNull()

    @Synchronized
    internal fun write(taken: Int, key: String, value: String?) {
        if (taken == generation) put(key, value)
    }

    private fun keys() = runCatching { disk.keys() }.getOrDefault(emptySet())

    private fun put(key: String, value: String?) {
        runCatching { disk.write(key, value) }
    }
}

/** The place of one draft. */
class DraftSlot internal constructor(private val store: DraftStore, private val taken: Int, private val key: String) {
    /** False once a sign-out has cleared the drafts. */
    val isLive: Boolean get() = store.isLive(taken)

    fun read(): String? = store.read(key)

    fun write(value: String?) = store.write(taken, key, value)
}
