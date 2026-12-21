package com.uesteibar.zirkular.push

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What the server does (RFC 8291 sending), so tests can hand the phone a real encrypted body. */
object WebPushSender {
    fun encrypt(to: PushKeys, plaintext: String): ByteArray {
        val sender = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = (sender.public as ECPublicKey).w
        val senderPoint = byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)
        val params = (sender.public as ECPublicKey).params
        val uaPublic = KeyFactory.getInstance("EC").generatePublic(
            ECPublicKeySpec(
                ECPoint(BigInteger(1, to.publicPoint.copyOfRange(1, 33)), BigInteger(1, to.publicPoint.copyOfRange(33, 65))),
                params,
            ),
        )
        val secret = KeyAgreement.getInstance("ECDH").apply { init(sender.private); doPhase(uaPublic, true) }.generateSecret()
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val ikm = expand(extract(to.auth, secret), "WebPush: info\u0000".toByteArray() + to.publicPoint + senderPoint, 32)
        val prk = extract(salt, ikm)
        val cek = expand(prk, "Content-Encoding: aes128gcm\u0000".toByteArray(), 16)
        val nonce = expand(prk, "Content-Encoding: nonce\u0000".toByteArray(), 12)
        val record = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
        }.doFinal(plaintext.toByteArray() + byteArrayOf(2))
        val rs = byteArrayOf(0, 0, 0x10, 0)
        return salt + rs + byteArrayOf(65) + senderPoint + record
    }

    fun encryptBase64Url(to: PushKeys, plaintext: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(encrypt(to, plaintext))

    private fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun extract(salt: ByteArray, ikm: ByteArray) = hmac(salt, ikm)
    private fun expand(prk: ByteArray, info: ByteArray, n: Int) = hmac(prk, info + byteArrayOf(1)).copyOf(n)

    private fun fixed(n: BigInteger): ByteArray {
        val raw = n.toByteArray()
        return ByteArray(32).also { out ->
            val src = if (raw.size > 32) raw.copyOfRange(raw.size - 32, raw.size) else raw
            src.copyInto(out, 32 - src.size)
        }
    }
}
