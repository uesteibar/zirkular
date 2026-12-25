package com.uesteibar.zirkular.replica

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long a write holds the later ones about the same thing, from when it goes out. This is only about when the next
 * one is sent, and takes nothing off the screen: a request given up may still be in.
 */
const val TURN_LIMIT_MS = 20_000L

/** A thing a write is about. Keys repeat between workspaces, so its workspace is part of it. */
internal data class About(val workspace: ReplicaKey?, val thing: String)

/**
 * Hands each write its turn: the server gets the writes about one thing in the order they were made. A refused write
 * has had its turn too. Matches `inTurn` in web/src/replica/store.ts.
 */
internal class Turns(private val scope: CoroutineScope) {
    /** A write whose turn is not over. [over]: it has its answer, or had its time. */
    inner class Turn(val about: Set<About>, private val guess: About?) {
        internal val over = CompletableDeferred<Unit>()
        private var made: About? = null

        /** The key the server gave the issue this write creates. */
        fun gave(key: String) {
            made = guess?.copy(thing = key)
        }

        /**
         * Why [other] must not go out, or null. It is about an issue that this device showed under a key of its own
         * making: only the server's answer says that the key is right, and with another one it is someone else's issue.
         */
        internal fun refusalFor(other: Turn): String? = when {
            guess == null || other.guess != null || guess !in other.about || made == guess -> null
            else -> made?.let { "${guess.thing} is now ${it.thing}. Make the change again there." } ?: ISSUE_NOT_CREATED
        }

        /** Runs [send], which holds the later writes until it returns or has had [TURN_LIMIT_MS]. */
        suspend fun <T> run(send: suspend () -> T): T {
            val limit = scope.launch {
                delay(TURN_LIMIT_MS)
                over.complete(Unit)
            }
            return try {
                send()
            } finally {
                limit.cancel()
            }
        }
    }

    private val unanswered = mutableListOf<Turn>()

    /**
     * Runs [write] with the turn of a write about [about]. Its place in the line is taken before this first suspends.
     * [guess] is the key a new issue shows under until the server gives it one.
     */
    suspend fun <T> take(about: Set<About>, guess: About?, write: suspend (turn: Turn, earlier: List<Turn>) -> T): T {
        val turn = Turn(about, guess)
        val earlier = synchronized(unanswered) {
            unanswered.filter { it.about.any(about::contains) }.also { unanswered += turn }
        }
        return try {
            write(turn, earlier)
        } finally {
            synchronized(unanswered) { unanswered -= turn }
            turn.over.complete(Unit)
        }
    }
}

/** Why a change to a new issue is not sent: the server has not said that it made the issue. */
const val ISSUE_NOT_CREATED = "The issue is not created yet, so the change was not saved."

/**
 * Waits for the [earlier] writes to be over, and for [first], which has [TURN_LIMIT_MS] to answer. Returns what [first]
 * answered; null when it said nothing by then: it may be in, so what comes after it goes out.
 */
internal suspend fun <T : Any> awaitTurn(earlier: List<Turns.Turn>, first: (suspend () -> T)?): T? = coroutineScope {
    val answer = CompletableDeferred<T>()
    val asked = first?.let { ask -> launch { answer.complete(ask()) } }
    if (asked != null) withTimeoutOrNull(TURN_LIMIT_MS) { asked.join() }
    earlier.forEach { it.over.await() }
    asked?.cancel()
    if (answer.isCompleted) answer.await() else null
}
