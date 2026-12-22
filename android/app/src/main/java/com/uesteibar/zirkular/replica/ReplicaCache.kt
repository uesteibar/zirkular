package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import java.io.File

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

/**
 * The replicas in `noBackupFilesDir`, as [WorkspaceFiles]. Plain JSON over kotlinx.serialization keeps the whole
 * ~2,000-event store (~410 KB) in one read without duplicating the 36-kind reducer into SQLite tables or breaking
 * optimistic overlays.
 */
class FileReplicaCache(
    directory: File,
    schemaVersion: Int = SCHEMA_VERSION,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ReplicaCache {
    private val files = WorkspaceFiles(directory, FILE_NAME, Replica.serializer(), schemaVersion, io)

    override suspend fun load(key: ReplicaKey): Replica? = files.load(key)
    override suspend fun save(key: ReplicaKey, replica: Replica) = files.save(key, replica)
    override suspend fun drop(key: ReplicaKey) = files.drop(key)
    override suspend fun clear() = files.clear()

    companion object {
        /** Bump whenever the Android replica representation or reducer semantics change. */
        const val SCHEMA_VERSION = 3
        private const val FILE_NAME = "replica"
    }
}
