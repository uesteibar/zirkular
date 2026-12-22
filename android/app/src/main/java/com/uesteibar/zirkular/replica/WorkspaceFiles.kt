package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
private data class Stored<T>(
    val schemaVersion: Int,
    val key: ReplicaKey,
    /** Named after what was kept here first: under another name, phones would lose the replica they hold. */
    @SerialName("replica") val value: T,
)

/**
 * What the phone keeps of each workspace between launches: one JSON file per workspace in [directory], which holds
 * nothing else, written atomically through a temp file beside it. Keyed to [ReplicaKey] + [schemaVersion]: a mismatch
 * drops the file, and reading as another account drops every file of the one before.
 */
class WorkspaceFiles<T>(
    private val directory: File,
    private val name: String,
    serializer: KSerializer<T>,
    private val schemaVersion: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val stored = Stored.serializer(serializer)
    private val lock = Mutex()

    suspend fun load(key: ReplicaKey): T? = lock.withLock {
        withContext(io) {
            deleteOtherAccounts(key)
            val file = fileOf(key)
            if (!file.exists()) return@withContext null
            val found = runCatching { ZkJson.decodeFromString(stored, file.readText()) }.getOrNull()
            if (found == null || found.schemaVersion != schemaVersion || found.key != key) {
                file.delete()
                return@withContext null
            }
            found.value
        }
    }

    suspend fun save(key: ReplicaKey, value: T) = lock.withLock {
        withContext(io) {
            val file = fileOf(key)
            val temp = File(directory, file.name + TEMP_SUFFIX)
            runCatching {
                directory.mkdirs()
                temp.writeText(ZkJson.encodeToString(stored, Stored(schemaVersion, key, value)))
                moveAtomically(temp, file)
            }.onFailure {
                temp.delete()
            }
            Unit
        }
    }

    /** Forgets one workspace. */
    suspend fun drop(key: ReplicaKey) = lock.withLock {
        withContext(io) {
            fileOf(key).delete()
            Unit
        }
    }

    /** Forgets those of every account but the one of [key]. */
    suspend fun keepOnlyAccountOf(key: ReplicaKey) = lock.withLock {
        withContext(io) { deleteOtherAccounts(key) }
    }

    /** Forgets them all. */
    suspend fun clear() = lock.withLock {
        withContext(io) { deleteAll { true } }
    }

    private fun deleteOtherAccounts(key: ReplicaKey) = deleteAll { !it.name.startsWith(accountPrefix(key)) }

    private fun deleteAll(which: (File) -> Boolean) {
        directory.listFiles().orEmpty().filter(which).forEach { it.delete() }
    }

    /** Hashed: neither the server's address nor an id belongs in a file name. */
    private fun accountPrefix(key: ReplicaKey) = "$name-${digest("${key.server}|${key.memberId}")}-"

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

    private companion object {
        const val TEMP_SUFFIX = ".tmp"
        const val DIGEST_BYTES = 8
    }
}
