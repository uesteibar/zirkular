package com.uesteibar.zirkular.ui.inbox

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.uesteibar.zirkular.ui.drafts.MAX_SAVED_CHARS
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.DemoTicket
import com.uesteibar.zirkular.api.InboxRow
import com.uesteibar.zirkular.api.ZirkularApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class InboxSegment { Decisions, Mentions }

private val DRAFTS = MapSerializer(String.serializer(), DecisionDraft.serializer())

/**
 * Shared UI state for the Inbox tab and `request/{id}` screens, held in `Shell` so switching tabs
 * or popping back from a request keeps segment selection, drafts and seen status intact.
 */
@Stable
class InboxUiState(
    private val onPersistScope: (ScopePage, Set<String>) -> Unit = { _, _ -> },
    /**
     * Remembered drafts per request ID: they survive folding a line, leaving and returning, and a switch of
     * workspace. A draft stays until the server has its answer.
     */
    val drafts: SnapshotStateMap<String, DecisionDraft> = mutableStateMapOf(),
) {
    /** The project ids picked on each page, as saved: some may not be in the data. */
    private var scopes by mutableStateOf(emptyMap<ScopePage, Set<String>>())

    fun picks(page: ScopePage): Set<String> = scopes[page].orEmpty()

    fun setPicks(page: ScopePage, ids: Set<String>) {
        scopes = scopes + (page to ids)
        onPersistScope(page, ids)
    }

    fun hydrateScopes(saved: Map<ScopePage, Set<String>>) {
        scopes = scopes + saved
    }

    var segment by mutableStateOf(InboxSegment.Decisions)
    var answeredOpen by mutableStateOf(false)
    var answeredPages by mutableIntStateOf(0)

    /** Pending request IDs the user has already opened in this session (clears unread dot). */
    var seenRequestIds by mutableStateOf(emptySet<String>())
        private set

    /** The drafts for the saved state; null when there is none, or too much to put there. */
    fun savedDrafts(): String? {
        if (drafts.isEmpty()) return null
        return Json.encodeToString(DRAFTS, drafts.toMap()).takeIf { it.length <= MAX_SAVED_CHARS }
    }

    fun restoreDrafts(saved: String) {
        Json.decodeFromString(DRAFTS, saved).forEach { (id, draft) -> drafts.getOrPut(id) { draft } }
    }

    /** The server has [sent]: it is no longer a draft, unless a newer one took its place. */
    fun answerTaken(requestId: String, sent: DecisionDraft) {
        if (drafts[requestId] == sent) drafts.remove(requestId)
    }

    /** Mention context passed when opening an issue from the Mentions tab. */
    var activeMentionRow by mutableStateOf<InboxRow?>(null)

    fun markSeen(ids: Collection<String>) {
        if (ids.isEmpty()) return
        seenRequestIds = seenRequestIds + ids
    }

    fun markSeen(id: String) {
        if (id !in seenRequestIds) seenRequestIds = seenRequestIds + id
    }

    fun reset() {
        segment = InboxSegment.Decisions
        answeredOpen = false
        answeredPages = 0
        seenRequestIds = emptySet()
        drafts.clear()
        activeMentionRow = null
    }
}

private const val TICKET_REFRESH_BEFORE_MS = 60_000L

/**
 * Caches short-lived HTML demo ticket URLs (`POST /api/attachments/{id}/ticket`), matching
 * `web/src/views/decision/demoUrl.ts`: one ticket per attachment while > 60 s remain.
 */
class DemoTicketCache(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val held = HashMap<String, DemoTicket>()

    suspend fun urlFor(api: ZirkularApi, credentials: Credentials, attachmentId: String): String {
        val now = clock()
        val cached = mutex.withLock {
            held[attachmentId]?.takeIf { it.expiresAt - now > TICKET_REFRESH_BEFORE_MS }
        }
        val ticket = cached ?: api.demoTicket(credentials, attachmentId).also { fresh ->
            mutex.withLock { held[attachmentId] = fresh }
        }
        val base = credentials.server.trimEnd('/')
        return if (ticket.url.startsWith("http://") || ticket.url.startsWith("https://")) {
            ticket.url
        } else {
            base + ticket.url
        }
    }

    suspend fun clear() {
        mutex.withLock { held.clear() }
    }
}
