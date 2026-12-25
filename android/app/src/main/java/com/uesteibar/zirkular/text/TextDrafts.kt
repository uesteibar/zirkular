package com.uesteibar.zirkular.text

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** How long after a send that did not reach the server it is tried again, while the app still counts itself live. */
const val RESEND_DELAY_MS = 10_000L

private const val CANNOT_SAVE = "Could not save your text"
private const val KEPT = "It is kept on this phone"

/** The server's codes for a write that will not go through however often it is sent. */
private val PERMANENT_REFUSALS = setOf("not_found", "forbidden", "invalid", "unprocessable", "too_large")

enum class TextTarget { Issue, Recurrence }

/** [field] is its name in the history and the API. */
enum class TextPart(val field: String) { Title("title"), Description("description") }

/** One field of one issue (or recurrence), of one member of one workspace of one server. */
@Serializable
data class DraftKey(val replica: ReplicaKey, val target: TextTarget, val id: String, val part: TextPart)

@Serializable
data class SavedDraft(val key: DraftKey, val draft: Draft)

/** Where drafts are kept between launches. [save] is given all of them each time. */
interface DraftFile {
    fun load(): List<SavedDraft>
    fun save(drafts: List<SavedDraft>)
}

/** What the server holds of a field now. */
sealed interface Look {
    data class Found(val text: String, val by: String?) : Look
    data object Gone : Look
    data object Unreachable : Look
}

/** The server, asked and written to with the credentials of the workspace a draft was typed in. */
interface DraftServer {
    suspend fun look(to: Credentials, key: DraftKey): Look
    suspend fun write(to: Credentials, key: DraftKey, text: String): WriteResult<*>
}

/**
 * The titles and descriptions being typed: a [TextField] for each, outliving its page while it has text to save,
 * kept on the phone so that it outlives the app, and sent when the app is live again, to the workspace it was
 * typed in and no other. Everything here runs on [scope]'s thread.
 */
class TextDrafts(
    private val file: DraftFile,
    private val server: DraftServer,
    private val session: () -> StoredSession?,
    private val scope: CoroutineScope,
    private val notify: (String) -> Unit,
) {
    /** A field and the pages that show it. */
    class Held internal constructor(val key: DraftKey) {
        lateinit var field: TextField
            internal set
        internal var pages = 0
        internal var refused = false

        /** How the last page to show the field says that a write failed. */
        internal var onFailure: ((retry: () -> Unit) -> Unit)? = null
    }

    private val held = HashMap<DraftKey, Held>()
    private val saved = LinkedHashMap<DraftKey, Draft>()

    /** The account the app is live for now, when it is. */
    private var liveFor: ReplicaKey? = null
    private var resend: Job? = null

    init {
        file.load().forEach { saved[it.key] = it.draft }
    }

    /** The field of [key]: the one that still has text to save, or a new one that starts from [stored]. */
    fun open(key: DraftKey, stored: String): Held = held[key] ?: create(key, stored).also { held[key] = it }

    /** A page shows [entry]; [onFailure] is how it says that a write failed. */
    fun attach(entry: Held, onFailure: (retry: () -> Unit) -> Unit) {
        val kept = held.getOrPut(entry.key) { entry }
        kept.pages++
        kept.onFailure = onFailure
    }

    /** The page is gone: what is unsaved is written, and nothing is kept of a field that has none. */
    fun detach(entry: Held) {
        if (held[entry.key] !== entry) return
        entry.pages--
        if (entry.pages > 0) return
        if (entry.field.unsaved == null) forget(entry.key) else entry.field.flush()
    }

    /** Sends what is kept each time [live] says the app is live, with the replica it is live on. */
    suspend fun follow(live: Flow<ReplicaKey?>) {
        live.distinctUntilChanged().collectLatest { key ->
            liveFor = key
            if (key != null) sendAll(key)
        }
    }

    /** Signing out: what was typed is not kept for whoever comes next. */
    fun clear() {
        resend?.cancel()
        held.values.forEach { it.field.discard() }
        held.clear()
        saved.clear()
        file.save(emptyList())
    }

    private fun create(key: DraftKey, stored: String): Held {
        val entry = Held(key)
        val draft = saved[key]
        entry.refused = draft?.refused == true
        entry.field = TextField(
            stored = stored,
            scope = scope,
            write = { write(entry, it) },
            onFailure = { retry -> failed(entry, retry) },
            draft = draft,
            onChange = { persist(entry) },
        )
        return entry
    }

    private fun persist(entry: Held) {
        // A field that was cleared away may still have a write on its way.
        if (held[entry.key] !== entry) return
        val draft = entry.field.draft()?.copy(refused = entry.refused)
        if (draft == saved[entry.key]) return
        if (draft == null) saved.remove(entry.key) else saved[entry.key] = draft
        file.save(saved.map { SavedDraft(it.key, it.value) })
    }

    private fun forget(key: DraftKey) {
        held.remove(key)
        if (saved.remove(key) != null) file.save(saved.map { SavedDraft(it.key, it.value) })
    }

    /** The credentials that write to [to], or null when this session cannot now. */
    private fun credentials(to: ReplicaKey): Credentials? {
        val now = session() ?: return null
        if (now.server != to.server || now.member.id != to.memberId) return null
        val slug = if (to.workspaceId == null) {
            // Typed before the phone knew its workspaces: only unambiguous while there is at most one.
            if (now.workspaces.size > 1) return null
            now.workspace?.slug
        } else {
            now.workspaces.firstOrNull { it.id == to.workspaceId }?.slug ?: return null
        }
        return Credentials(now.server, now.token, slug)
    }

    private suspend fun write(entry: Held, text: String): Boolean {
        val to = credentials(entry.key.replica) ?: return false
        val result = server.write(to, entry.key, text)
        entry.refused = result is WriteResult.Refused && result.code in PERMANENT_REFUSALS
        if (result is WriteResult.Refused && result.offline) sendLater()
        return result is WriteResult.Ok
    }

    private fun failed(entry: Held, retry: () -> Unit) {
        // Once the issue is gone and no page shows the field, "your text is still here" would not be true.
        val page = entry.onFailure.takeIf { entry.pages > 0 || !entry.refused }
        if (page != null) {
            page(retry)
        } else if (entry.refused) {
            notify("$CANNOT_SAVE to ${entry.key.id}. $KEPT")
        }
    }

    private fun sendLater() {
        if (resend?.isActive == true) return
        resend = scope.launch {
            delay(RESEND_DELAY_MS)
            resend = null
            liveFor?.let { sendAll(it) }
        }
    }

    private fun sendAll(live: ReplicaKey) {
        saved.filter { (key, draft) ->
            key.replica.server == live.server && key.replica.memberId == live.memberId && draft.text != null && !draft.refused
        }.keys.toList().forEach { scope.launch { send(it) } }
    }

    /** Reads what the server holds first, so that a change made meanwhile is shown, then writes: the last save wins. */
    private suspend fun send(key: DraftKey) {
        val draft = saved[key] ?: return
        val to = credentials(key.replica) ?: return
        val entry = open(key, draft.base)
        when (val look = server.look(to, key)) {
            Look.Unreachable -> sendLater()
            Look.Gone -> {
                entry.refused = true
                persist(entry)
                notify("${key.id} is gone, so your text was not saved. $KEPT")
            }
            is Look.Found -> {
                entry.field.moved(look.text, look.by)
                entry.field.flush()
            }
        }
    }
}
