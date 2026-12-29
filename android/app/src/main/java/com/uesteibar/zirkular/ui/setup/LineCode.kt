package com.uesteibar.zirkular.ui.setup

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.ConnectCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** A new code lasts at least this long here, so that a phone with a wrong clock does not ask for one after the other. */
private const val LEAST_MS = 60_000L

/** A timer may fire a moment early. */
private const val AFTER_MS = 50L

/** The line that brings an agent in, for its chat. */
fun lineFor(server: String, code: String, way: Way?): String = "Set me up on Zirkular: read ${startPage(server, code, way)} and do what it says."

/**
 * The code of the line to send. The server ends it after 10 minutes, so a new one is made when it runs out before an
 * agent came. Someone has to look at the page for that: [follow] runs only then.
 */
@Stable
class LineCode(
    private val kept: () -> Kept?,
    private val keep: (Kept.() -> Kept) -> Unit,
    private val make: suspend () -> ConnectCode,
    private val now: () -> Long,
) {
    /** The code took the place of one that stopped working. */
    var isRenewed by mutableStateOf(false)
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Keeps a valid code until no new one can be made. */
    suspend fun follow() {
        while (renew()) delay((kept()?.until ?: 0) - now() + AFTER_MS)
    }

    private suspend fun renew(): Boolean {
        val old = kept()
        if (old?.code != null && old.until > now()) return true
        try {
            val made = make()
            keep { copy(code = made.code, until = maxOf(made.expiresAt, now() + LEAST_MS), sharedAt = null) }
            isRenewed = old?.code != null
            hasFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            hasFailed = true
        }
        return !hasFailed
    }
}
