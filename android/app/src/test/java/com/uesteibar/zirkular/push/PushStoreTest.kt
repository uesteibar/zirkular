package com.uesteibar.zirkular.push

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.uesteibar.zirkular.session.AesGcmBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class PushStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val scopes = mutableListOf<CoroutineScope>()
    private val file by lazy { File(folder.root, "push.preferences_pb") }
    private val keys = WebPushCrypto.generateKeys()

    @After
    fun close() = scopes.forEach { it.cancel() }

    private suspend fun open(secretKey: SecretKey = key): PushStore {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also(scopes::add)
        return PushStore(PreferenceDataStoreFactory.create(scope = scope) { file }, AesGcmBox { secretKey })
    }

    @Test
    fun `nothing is on until keys are saved`() = runBlocking {
        assertNull(open().load())
    }

    @Test
    fun `keys and the endpoint come back after a restart`() = runBlocking {
        open().save(PushState(keys, endpoint = "https://relay.example.test/p/x", boundTo = "fp"))

        val back = open().load()!!

        assertArrayEquals(keys.privatePkcs8, back.keys.privatePkcs8)
        assertArrayEquals(keys.auth, back.keys.auth)
        assertEquals("https://relay.example.test/p/x", back.endpoint)
        assertEquals("fp", back.boundTo)
    }

    @Test
    fun `the private key is not readable on disk`() = runBlocking {
        open().save(PushState(keys, endpoint = null, boundTo = null))

        val onDisk = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(onDisk.contains(keys.p256dh))
        assertFalse(onDisk.contains(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(keys.privatePkcs8)))
    }

    @Test
    fun `keys that no longer open are dropped, so push is off and asks again`() = runBlocking {
        open().save(PushState(keys, endpoint = "https://relay.example.test/p/x", boundTo = "fp"))

        assertNull(open(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()).load())
        assertNull(open().load())
    }

    @Test
    fun `wiping removes the keys but not the answer to the permission card`() = runBlocking {
        val store = open()
        store.save(PushState(keys, null, null))
        store.markCardShown()
        store.setPermissionRefused(true)

        store.wipe()

        assertNull(store.load())
        assertTrue(store.cardShown())
        assertTrue(store.permissionRefused())
    }

    @Test
    fun `the card is not shown until it has been`() = runBlocking {
        val store = open()
        assertFalse(store.cardShown())

        store.markCardShown()

        assertTrue(open().cardShown())
    }
}
