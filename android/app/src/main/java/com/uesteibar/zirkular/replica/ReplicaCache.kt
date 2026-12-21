package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persists the confirmed replica between launches so the app opens with data at once, even offline.
 * Keyed to server + member + [FileReplicaCache.SCHEMA_VERSION]: a mismatch drops the file and starts
 * from a fresh snapshot, so an older build's reducer or another account can never bleed into this one.
 */
interface ReplicaCache {
    suspend fun load(server: String, memberId: String): Replica?
    suspend fun save(server: String, memberId: String, replica: Replica)
    suspend fun clear()
}

@Serializable
internal data class CachedReplica(
    val schemaVersion: Int,
    val server: String,
    val memberId: String,
    val replica: Replica,
)

/**
 * Single serialized JSON file in `noBackupFilesDir`, written atomically via a sibling temp file.
 * Plain JSON over kotlinx.serialization keeps the whole ~2,000-event store (~410 KB) in one read
 * without duplicating the 36-kind reducer into SQLite tables or breaking optimistic overlays.
 */
class FileReplicaCache(
    private val directory: File,
    private val schemaVersion: Int = SCHEMA_VERSION,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ReplicaCache {
    private val lock = Mutex()
    private val file get() = File(directory, FILE_NAME)
    private val temp get() = File(directory, TEMP_NAME)

    override suspend fun load(server: String, memberId: String): Replica? = lock.withLock {
        withContext(io) {
            if (!file.exists()) return@withContext null
            val cached = runCatching {
                ZkJson.decodeFromString(CachedReplica.serializer(), file.readText())
            }.getOrNull()
            if (cached == null || cached.schemaVersion != schemaVersion || cached.server != server || cached.memberId != memberId) {
                deleteFiles()
                return@withContext null
            }
            cached.replica
        }
    }

    override suspend fun save(server: String, memberId: String, replica: Replica) = lock.withLock {
        withContext(io) {
            runCatching {
                directory.mkdirs()
                val text = ZkJson.encodeToString(
                    CachedReplica.serializer(),
                    CachedReplica(schemaVersion, server, memberId, replica),
                )
                temp.writeText(text)
                moveAtomically(temp, file)
            }.onFailure {
                temp.delete()
            }
            Unit
        }
    }

    override suspend fun clear() = lock.withLock {
        withContext(io) {
            deleteFiles()
        }
    }

    private fun deleteFiles() {
        file.delete()
        temp.delete()
    }

    private fun moveAtomically(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        /** Bump whenever the Android replica representation or reducer semantics change. */
        const val SCHEMA_VERSION = 2
        private const val FILE_NAME = "replica-cache.json"
        private const val TEMP_NAME = "replica-cache.json.tmp"
    }
}
