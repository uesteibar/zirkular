package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A push body that cannot be opened with this device's keys: it is dropped, never shown. */
class PushDecryptException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * What this device keeps to open pushes (RFC 8291): a P-256 key pair and a 16-byte auth secret.
 * The server gets the public point and the secret; the private key never leaves the phone.
 */
class PushKeys(val privatePkcs8: ByteArray, val publicPoint: ByteArray, val auth: ByteArray) {
    val p256dh: String get() = b64Encode(publicPoint)
    val authSecret: String get() = b64Encode(auth)

    fun toJson(): String = ZkJson.encodeToString(
        Stored.serializer(),
        Stored(b64Encode(privatePkcs8), b64Encode(publicPoint), b64Encode(auth)),
    )

    override fun toString() = "PushKeys(p256dh=$p256dh, …)"

    @Serializable
    private data class Stored(val priv: String, val pub: String, val auth: String)

    companion object {
        fun fromJson(text: String): PushKeys {
            val s = ZkJson.decodeFromString(Stored.serializer(), text)
            return PushKeys(b64Decode(s.priv), b64Decode(s.pub), b64Decode(s.auth))
        }
    }
}

private val B64Encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
private val B64Decoder: Base64.Decoder = Base64.getUrlDecoder()

internal fun b64Encode(bytes: ByteArray): String = B64Encoder.encodeToString(bytes)
internal fun b64Decode(text: String): ByteArray = B64Decoder.decode(text)

/** RFC 8291 `aes128gcm` receiving, with the JDK's and Android's own ECDH, HMAC and AES-GCM. */
object WebPushCrypto {
    private const val SALT_LEN = 16
    private const val POINT_LEN = 65
    private const val HEADER_FIXED = SALT_LEN + 4 + 1
    private const val TAG_LEN = 16
    private const val MIN_RECORD = TAG_LEN + 2
    private const val LAST_RECORD_DELIMITER = 0x02
    private val KEY_INFO = "WebPush: info\u0000".toByteArray(Charsets.US_ASCII)
    private val CEK_INFO = "Content-Encoding: aes128gcm\u0000".toByteArray(Charsets.US_ASCII)
    private val NONCE_INFO = "Content-Encoding: nonce\u0000".toByteArray(Charsets.US_ASCII)

    private val curve: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    fun generateKeys(): PushKeys {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = (pair.public as ECPublicKey).w
        val auth = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        return PushKeys(pair.private.encoded, point(w.affineX, w.affineY), auth)
    }

    /** Keys from raw values, for the RFC's example. [privateScalar] is the 32-byte private value. */
    fun keysFromRaw(privateScalar: ByteArray, publicPoint: ByteArray, auth: ByteArray): PushKeys {
        val key = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, privateScalar), curve))
        return PushKeys(key.encoded, publicPoint, auth)
    }

    fun decryptBase64Url(body: String, keys: PushKeys): ByteArray =
        decrypt(
            try {
                b64Decode(body.trim())
            } catch (e: IllegalArgumentException) {
                throw PushDecryptException("the push body is not base64url", e)
            },
            keys,
        )

    /** One record, as the server sends it: salt, record size, the sender's key, then the sealed record. */
    fun decrypt(body: ByteArray, keys: PushKeys): ByteArray {
        try {
            if (body.size < HEADER_FIXED) throw PushDecryptException("the push body is too short")
            val salt = body.copyOfRange(0, SALT_LEN)
            val recordSize = ((body[16].toLong() and 0xff) shl 24) or ((body[17].toLong() and 0xff) shl 16) or
                ((body[18].toLong() and 0xff) shl 8) or (body[19].toLong() and 0xff)
            val idLen = body[20].toInt() and 0xff
            if (idLen != POINT_LEN || body.size < HEADER_FIXED + idLen + MIN_RECORD) {
                throw PushDecryptException("the push body has no sender key")
            }
            val senderPoint = body.copyOfRange(HEADER_FIXED, HEADER_FIXED + idLen)
            val sealed = body.copyOfRange(HEADER_FIXED + idLen, body.size)
            if (recordSize < MIN_RECORD || sealed.size > recordSize) throw PushDecryptException("the push body is not one record")

            val secret = ecdh(keys.privatePkcs8, senderPoint)
            val ikm = hkdfExpand(hkdfExtract(keys.auth, secret), KEY_INFO + keys.publicPoint + senderPoint, 32)
            val prk = hkdfExtract(salt, ikm)
            val cek = hkdfExpand(prk, CEK_INFO, 16)
            val nonce = hkdfExpand(prk, NONCE_INFO, 12)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(TAG_LEN * 8, nonce))
            }
            return unpad(cipher.doFinal(sealed))
        } catch (e: PushDecryptException) {
            throw e
        } catch (e: Exception) {
            throw PushDecryptException("the push body does not open with this device's keys", e)
        }
    }

    /** The record is the message, a 0x02 (last record), then zeros. */
    private fun unpad(record: ByteArray): ByteArray {
        var end = record.size
        while (end > 0 && record[end - 1].toInt() == 0) end--
        if (end == 0 || (record[end - 1].toInt() and 0xff) != LAST_RECORD_DELIMITER) {
            throw PushDecryptException("the push record has no end marker")
        }
        return record.copyOfRange(0, end - 1)
    }

    private fun ecdh(privatePkcs8: ByteArray, senderPoint: ByteArray): ByteArray {
        val factory = KeyFactory.getInstance("EC")
        val priv: PrivateKey = factory.generatePrivate(PKCS8EncodedKeySpec(privatePkcs8))
        val x = BigInteger(1, senderPoint.copyOfRange(1, 33))
        val y = BigInteger(1, senderPoint.copyOfRange(33, 65))
        val pub = factory.generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
        return KeyAgreement.getInstance("ECDH").apply {
            init(priv)
            doPhase(pub, true)
        }.generateSecret()
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray) = hmac(salt, ikm)

    /** Every length this needs is at most one hash block (32 bytes), so one round of HKDF-Expand. */
    private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray =
        hmac(prk, info + byteArrayOf(1)).copyOf(length)

    private fun point(x: BigInteger, y: BigInteger): ByteArray = byteArrayOf(0x04) + fixed32(x) + fixed32(y)

    private fun fixed32(n: BigInteger): ByteArray {
        val raw = n.toByteArray()
        return ByteArray(32).also { out ->
            val src = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
            src.copyInto(out, 32 - src.size)
        }
    }
}
