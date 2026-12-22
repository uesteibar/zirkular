package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Whose replica it is: one member's, on one server, of one workspace (null before the phone knows which there are). */
@Serializable
data class ReplicaKey(val server: String, val memberId: String, val workspaceId: String? = null)

/** The replica that the open workspace of this session reads. */
val StoredSession.replicaKey: ReplicaKey get() = ReplicaKey(server, member.id, workspace?.id)

/**
 * Persists the confirmed replica of each workspace between launches, so the app and a switch open with
 * data at once, even offline. Keyed to [ReplicaKey] + [FileReplicaCache.SCHEMA_VERSION]: a mismatch drops
 * the file and starts from a fresh snapshot, so an older build's reducer or another account can never
 * bleed into this one.
 */
interface ReplicaCache {
    suspend fun load(key: ReplicaKey): Replica?
    suspend fun save(key: ReplicaKey, replica: Replica)

    /** Forgets one workspace. */
    suspend fun drop(key: ReplicaKey)

    /** Forgets them all. */
    suspend fun clear()
}

@Serializable
internal data class CachedReplica(
    val schemaVersion: Int,
    val key: ReplicaKey,
    val replica: Replica,
)

/**
 * One serialized JSON file per workspace in `noBackupFilesDir`, written atomically via a sibling temp file.
 * Plain JSON over kotlinx.serialization keeps the whole ~2,000-event store (~410 KB) in one read
 * without duplicating the 36-kind reducer into SQLite tables or breaking optimistic overlays.
 */
class FileReplicaCache(
    private val directory: File,
    private val schemaVersion: Int = SCHEMA_VERSION,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ReplicaCache {
    private val lock = Mutex()

    override suspend fun load(key: ReplicaKey): Replica? = lock.withLock {
        withContext(io) {
            deleteAll { !it.name.startsWith(accountPrefix(key)) }
            val file = fileOf(key)
            if (!file.exists()) return@withContext null
            val cached = runCatching {
                ZkJson.decodeFromString(CachedReplica.serializer(), file.readText())
            }.getOrNull()
            if (cached == null || cached.schemaVersion != schemaVersion || cached.key != key) {
                file.delete()
                return@withContext null
            }
            cached.replica
        }
    }

    override suspend fun save(key: ReplicaKey, replica: Replica) = lock.withLock {
        withContext(io) {
            val file = fileOf(key)
            val temp = File(directory, file.name + TEMP_SUFFIX)
            runCatching {
                directory.mkdirs()
                temp.writeText(ZkJson.encodeToString(CachedReplica.serializer(), CachedReplica(schemaVersion, key, replica)))
                moveAtomically(temp, file)
            }.onFailure {
                temp.delete()
            }
            Unit
        }
    }

    override suspend fun drop(key: ReplicaKey) = lock.withLock {
        withContext(io) {
            fileOf(key).delete()
            Unit
        }
    }

    override suspend fun clear() = lock.withLock {
        withContext(io) { deleteAll { true } }
    }

    private fun deleteAll(which: (File) -> Boolean) {
        directory.listFiles().orEmpty().filter(which).forEach { it.delete() }
    }

    /** Hashed: neither the server's address nor an id belongs in a file name. */
    private fun accountPrefix(key: ReplicaKey) = "replica-${digest("${key.server}|${key.memberId}")}-"

    private fun fileOf(key: ReplicaKey) = File(directory, accountPrefix(key) + digest(key.workspaceId.orEmpty()) + ".json")

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(DIGEST_BYTES).joinToString("") { "%02x".format(it) }

    private fun moveAtomically(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        /** Bump whenever the Android replica representation or reducer semantics change. */
        const val SCHEMA_VERSION = 3
        private const val TEMP_SUFFIX = ".tmp"
        private const val DIGEST_BYTES = 8
    }
}
