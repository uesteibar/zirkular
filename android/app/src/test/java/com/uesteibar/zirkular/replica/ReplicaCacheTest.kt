package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ReplicaCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sampleReplica(): Replica {
        val snapshot = ZkJson.decodeFromString(
            Snapshot.serializer(),
            File("../parity/recorded-snapshot.json").readText(),
        )
        return fromSnapshot(snapshot)
    }

    private val home = ReplicaKey("http://example.test", "m1", "w_home")

    private fun files(dir: File) = dir.list().orEmpty().toList()

    @Test fun missingFileReturnsNull() = runTest {
        val cache = FileReplicaCache(temp.newFolder("cache"))
        assertNull(cache.load(home))
    }

    @Test fun savesAndLoadsTheReplicaOfEachWorkspace() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        val replica = sampleReplica()
        val work = home.copy(workspaceId = "w_work")

        cache.save(home, replica)
        cache.save(work, Replica(seq = 7))

        assertEquals(replica, cache.load(home))
        assertEquals(Replica(seq = 7), cache.load(work))
        assertEquals("one file each, no temp file left", 2, files(dir).size)
    }

    @Test fun anotherAccountStartsEmptyAndLeavesNothingOfTheOneBefore() = runTest {
        val others = mapOf(
            "another member" to home.copy(memberId = "m2"),
            "another server" to home.copy(server = "http://two.example.test"),
        )
        for ((what, other) in others) {
            val dir = temp.newFolder()
            val cache = FileReplicaCache(dir)
            cache.save(home, sampleReplica())
            cache.save(home.copy(workspaceId = "w_work"), sampleReplica())

            assertNull(what, cache.load(other))
            assertEquals(what, emptyList<String>(), files(dir))
        }
    }

    @Test fun theFileFromBeforeWorkspacesIsRemoved() = runTest {
        val dir = temp.newFolder("cache")
        File(dir, "replica-cache.json").writeText("{}")

        assertNull(FileReplicaCache(dir).load(home))
        assertEquals(emptyList<String>(), files(dir))
    }

    @Test fun differentSchemaVersionDropsCacheAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        FileReplicaCache(dir, schemaVersion = 1).save(home, sampleReplica())

        assertNull(FileReplicaCache(dir, schemaVersion = 2).load(home))
        assertEquals(emptyList<String>(), files(dir))
    }

    @Test fun aCacheFromBeforeDueTimesStillLoads() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        val dayOnly = sampleReplica().let { r -> r.issues.values.first().copy(dueDate = "2026-12-24") }
        val timed = dayOnly.copy(dueTime = "15:00", dueTz = "Europe/Madrid", dueAt = 1_798_120_800_000)
        cache.save(home, Replica(issues = mapOf(timed.key to timed)))
        val file = File(dir, files(dir).single())
        val fields = Regex(""","due_(time|tz|at)":("[^"]*"|\d+)""")
        assertEquals(3, fields.findAll(file.readText()).count())
        file.writeText(file.readText().replace(fields, ""))

        assertEquals(dayOnly, cache.load(home)?.issues?.get(dayOnly.key))
    }

    /** The version before views. A cache of it has none, and only a fresh snapshot brings them. */
    @Test fun aCacheFromBeforeViewsIsLeftForAFreshSnapshot() = runTest {
        val dir = temp.newFolder("cache")
        FileReplicaCache(dir, schemaVersion = 4).save(home, sampleReplica())

        assertNull(FileReplicaCache(dir).load(home))
    }

    @Test fun corruptFileIsDroppedAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        cache.save(home, sampleReplica())
        File(dir, files(dir).single()).writeText("{not valid json")

        assertNull(cache.load(home))
        assertEquals(emptyList<String>(), files(dir))
    }

    @Test fun droppingOneWorkspaceKeepsTheOthersAndClearRemovesThemAll() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        val work = home.copy(workspaceId = "w_work")
        cache.save(home, sampleReplica())
        cache.save(work, Replica(seq = 7))

        cache.drop(home)
        assertNull(cache.load(home))
        assertEquals(Replica(seq = 7), cache.load(work))

        cache.clear()
        assertEquals(emptyList<String>(), files(dir))
    }
}
