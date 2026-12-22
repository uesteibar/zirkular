package com.uesteibar.zirkular.session

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SessionStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = newKey()
    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "session.preferences_pb") }
    private val member = Member(id = "m_1", kind = "human", name = "Ada Lovelace", short = "ada", avatar = "AL")
    private val session = StoredSession(server = "http://10.0.2.2:4000", token = "zkd_0123456789abcdef", member = member)

    @After
    fun close() = scopes.forEach { it.cancel() }

    /**
     * A store as the app opens it after a restart: a fresh DataStore over the same file.
     * DataStore lets go of the file only once the old scope has finished, not when it is cancelled.
     */
    private suspend fun open(secretKey: SecretKey = key): SessionStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return SessionStore(PreferenceDataStoreFactory.create(scope = scope) { file }, AesGcmBox { secretKey })
    }

    @Test
    fun `a saved session comes back after a restart`() = runBlocking {
        open().save(session)

        assertEquals(session, open().load())
    }

    @Test
    fun `the token and server are not readable on disk`() = runBlocking {
        open().save(session)

        val onDisk = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(onDisk.contains("zkd_0123456789abcdef"))
        assertFalse(onDisk.contains("10.0.2.2"))
    }

    @Test
    fun `clearing forgets the session`() = runBlocking {
        val store = open()
        store.save(session)

        store.clear()

        assertNull(open().load())
    }

    @Test
    fun `a session saved before workspaces still opens, with none known`() = runBlocking {
        val before = """{"server":"http://10.0.2.2:4000","token":"zkd_0","member":{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL"}}"""

        val session = ZkJson.decodeFromString(StoredSession.serializer(), before)

        assertNull(session.workspace)
        assertEquals(Credentials("http://10.0.2.2:4000", "zkd_0", workspace = null), session.credentials)
    }

    @Test
    fun `a session the key cannot open is dropped`() = runBlocking {
        open().save(session)

        assertNull(open(newKey()).load())
        assertNull(open().load())
    }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
}
