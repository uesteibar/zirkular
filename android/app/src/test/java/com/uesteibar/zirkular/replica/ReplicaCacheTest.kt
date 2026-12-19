package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun missingFileReturnsNull() = runTest {
        val cache = FileReplicaCache(temp.newFolder("cache"))
        assertNull(cache.load("http://example.test", "m1"))
    }

    @Test fun savesAndLoadsReplicaForMatchingKey() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        val replica = sampleReplica()

        cache.save("http://example.test", "m1", replica)

        assertEquals(replica, cache.load("http://example.test", "m1"))
        assertFalse(File(dir, "replica-cache.json.tmp").exists())
    }

    @Test fun differentMemberDropsCacheAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        cache.save("http://example.test", "m1", sampleReplica())

        assertNull(cache.load("http://example.test", "m2"))
        assertFalse(File(dir, "replica-cache.json").exists())
    }

    @Test fun differentServerDropsCacheAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        cache.save("http://one.example.test", "m1", sampleReplica())

        assertNull(cache.load("http://two.example.test", "m1"))
        assertFalse(File(dir, "replica-cache.json").exists())
    }

    @Test fun differentSchemaVersionDropsCacheAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        val v1 = FileReplicaCache(dir, schemaVersion = 1)
        val v2 = FileReplicaCache(dir, schemaVersion = 2)
        v1.save("http://example.test", "m1", sampleReplica())

        assertNull(v2.load("http://example.test", "m1"))
        assertFalse(File(dir, "replica-cache.json").exists())
    }

    @Test fun corruptFileIsDroppedAndReturnsNull() = runTest {
        val dir = temp.newFolder("cache")
        File(dir, "replica-cache.json").writeText("{not valid json")
        val cache = FileReplicaCache(dir)

        assertNull(cache.load("http://example.test", "m1"))
        assertFalse(File(dir, "replica-cache.json").exists())
    }

    @Test fun clearRemovesStoredCache() = runTest {
        val dir = temp.newFolder("cache")
        val cache = FileReplicaCache(dir)
        cache.save("http://example.test", "m1", sampleReplica())

        cache.clear()

        assertFalse(File(dir, "replica-cache.json").exists())
        assertNull(cache.load("http://example.test", "m1"))
    }
}
