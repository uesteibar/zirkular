package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.PushSubscription
import com.uesteibar.zirkular.api.ZirkularApi
import java.security.MessageDigest

/** Push cannot be set up: no Firebase token (no Play services, or Firebase not reachable yet). */
class PushUnavailableException(message: String) : Exception(message)

/** The Firebase registration token for this install, or null when there is none. */
fun interface PushTokenSource {
    suspend fun token(): String?
}

/** The relay turns a Firebase token into the https endpoint the server sends to. */
fun interface PushRelay {
    suspend fun register(token: String): String
}

/**
 * Turns push on and off for this phone and keeps the registration current: the relay's endpoint for the
 * Firebase token, and the server's copy of it. A failed turn on leaves push off, with no keys kept.
 */
class PushRegistrar(
    private val api: ZirkularApi,
    private val store: PushStore,
    private val tokens: PushTokenSource,
    private val relay: PushRelay,
    private val credentials: suspend () -> Credentials?,
) {
    suspend fun enabled(): Boolean = store.load() != null

    /** Throws when it cannot finish; the caller says why. Leaves push off in that case. */
    suspend fun turnOn() {
        val creds = credentials() ?: throw PushUnavailableException("Not signed in")
        val token = tokens.token() ?: throw PushUnavailableException("No Firebase token")
        val keys = store.load()?.keys ?: WebPushCrypto.generateKeys()
        store.save(PushState(keys, endpoint = null, boundTo = null))
        try {
            register(creds, token, keys)
        } catch (e: Exception) {
            store.wipe()
            throw e
        }
    }

    /** Throws when the server cannot be reached or refuses, and then push stays on. */
    suspend fun turnOff() {
        val creds = credentials()
        if (creds != null) api.deletePush(creds)
        store.wipe()
    }

    /** The token changed: register it again with the same keys, when push is on. */
    suspend fun onNewToken(token: String) {
        val state = store.load() ?: return
        val creds = credentials() ?: return
        runCatching { register(creds, token, state.keys) }
    }

    /**
     * App start, and a new session: when push is on but its endpoint is missing, or belongs to another device
     * token, register again. A failure is left for the next start.
     */
    suspend fun ensureRegistered() {
        val state = store.load() ?: return
        val creds = credentials() ?: return
        if (state.endpoint != null && state.boundTo == fingerprint(creds)) return
        val token = tokens.token() ?: return
        runCatching { register(creds, token, state.keys) }
    }

    /** Sign out or a 401: the keys go. */
    suspend fun wipe() = store.wipe()

    private suspend fun register(creds: Credentials, token: String, keys: PushKeys) {
        val endpoint = relay.register(token)
        api.putPush(creds, PushSubscription(endpoint, keys.p256dh, keys.authSecret))
        store.save(PushState(keys, endpoint, fingerprint(creds)))
    }

    /** Which device token the server's copy belongs to, without keeping the token. */
    private fun fingerprint(creds: Credentials): String =
        MessageDigest.getInstance("SHA-256").digest(creds.token.toByteArray()).take(FINGERPRINT_BYTES)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val FINGERPRINT_BYTES = 8
    }
}
