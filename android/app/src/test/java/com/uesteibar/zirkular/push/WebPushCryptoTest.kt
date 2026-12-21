package com.uesteibar.zirkular.push

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class WebPushCryptoTest {
    private fun b64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)

    /** RFC 8291 section 5: the example message and the user agent's keys, byte for byte. */
    private val rfcKeys = WebPushCrypto.keysFromRaw(
        privateScalar = b64("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"),
        publicPoint = b64("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
        auth = b64("BTBZMqHH6r4Tts7J_aSIgg"),
    )

    private val rfcBody =
        "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN"

    @Test
    fun `decrypts the RFC 8291 section 5 example`() {
        val plain = WebPushCrypto.decrypt(b64(rfcBody), rfcKeys)

        assertEquals("When I grow up, I want to be a watermelon", String(plain, Charsets.UTF_8))
    }

    @Test
    fun `decrypts a body given as the base64url text FCM carries in data p`() {
        assertEquals(
            "When I grow up, I want to be a watermelon",
            String(WebPushCrypto.decryptBase64Url(rfcBody, rfcKeys), Charsets.UTF_8),
        )
    }

    @Test
    fun `a changed byte fails to decrypt instead of giving other text`() {
        val body = b64(rfcBody).also { it[it.size - 3] = (it[it.size - 3].toInt() xor 1).toByte() }

        assertThrows(PushDecryptException::class.java) { WebPushCrypto.decrypt(body, rfcKeys) }
    }

    @Test
    fun `keys of another device fail to decrypt`() {
        val other = WebPushCrypto.generateKeys()

        assertThrows(PushDecryptException::class.java) { WebPushCrypto.decrypt(b64(rfcBody), other) }
    }

    @Test
    fun `a body that is too short or not one record is refused`() {
        assertThrows(PushDecryptException::class.java) { WebPushCrypto.decrypt(ByteArray(20), rfcKeys) }
        val twoRecords = b64(rfcBody).also { it[18] = 0; it[19] = 0; it[20] = 0; it[21] = 30 } // rs = 30, body is longer
        assertThrows(PushDecryptException::class.java) { WebPushCrypto.decrypt(twoRecords, rfcKeys) }
    }

    @Test
    fun `generated keys are a P-256 point and a 16-byte auth secret, different every time`() {
        val a = WebPushCrypto.generateKeys()
        val b = WebPushCrypto.generateKeys()

        assertEquals(65, a.publicPoint.size)
        assertEquals(0x04, a.publicPoint[0].toInt())
        assertEquals(16, a.auth.size)
        assert(!a.auth.contentEquals(b.auth))
        assert(!a.publicPoint.contentEquals(b.publicPoint))
    }

    @Test
    fun `keys survive being written down and read back`() {
        val keys = WebPushCrypto.generateKeys()

        val back = PushKeys.fromJson(keys.toJson())

        assertArrayEquals(keys.privatePkcs8, back.privatePkcs8)
        assertArrayEquals(keys.publicPoint, back.publicPoint)
        assertArrayEquals(keys.auth, back.auth)
    }
}
