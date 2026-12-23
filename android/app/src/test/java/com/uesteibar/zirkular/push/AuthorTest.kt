package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaCache
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuthorTest {
    private fun member(id: String) = Member(id = id, kind = "human", name = id, short = id, avatar = "AA")
    private val me = member("m_me")
    private val session = StoredSession(
        server = "https://z.example.test",
        token = "t",
        member = me,
        workspaces = listOf(Workspace("w_home", "home", "Home"), Workspace("w_work", "work", "Work")),
        recent = listOf("w_home"),
    )

    /** What is kept on disk, by workspace id. */
    private class Kept(private val replicas: Map<String?, Replica>) : ReplicaCache {
        override suspend fun load(key: ReplicaKey) = replicas[key.workspaceId]
        override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
        override suspend fun drop(key: ReplicaKey) = Unit
        override suspend fun clear() = Unit
    }

    private fun replica(vararg ids: String) = Replica(members = ids.associateWith(::member))
    private val kept = Kept(mapOf("w_home" to replica("m_home"), "w_work" to replica("m_work")))

    private fun find(slug: String?, id: String, open: Replica = Replica.EMPTY, of: StoredSession? = session) =
        runBlocking { authorOf(of, slug, id, open, kept) }?.id

    @Test
    fun `is taken from the replica in memory, else from what is kept of the push's workspace`() {
        assertEquals("m_open", find("work", "m_open", open = replica("m_open")))
        assertEquals("m_work", find("work", "m_work"))
        assertNull(find("work", "m_home"))
    }

    @Test
    fun `a push that names no workspace is of the open one`() = assertEquals("m_home", find(null, "m_home"))

    @Test
    fun `is nobody when signed out, or for a workspace this phone does not know`() {
        assertNull(find("home", "m_home", of = null))
        assertNull(find("gone", "m_home"))
    }
}
