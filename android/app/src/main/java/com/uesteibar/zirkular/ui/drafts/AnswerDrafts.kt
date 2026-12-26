package com.uesteibar.zirkular.ui.drafts

import androidx.compose.runtime.mutableStateMapOf
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import kotlinx.serialization.json.Json

/** The box of the answer to one request: `answer:<request id>`. */
private const val ANSWER_BOX = "answer:"

internal fun isAnswerBox(box: String) = box.startsWith(ANSWER_BOX)

/**
 * The answers [owner] is writing in one workspace, by request id. Each change is on disk as it is made, so
 * leaving the app in any way keeps them. One goes when the server has it, or when the request turns out to be
 * answered or withdrawn. Taken before a sign-out, it writes nothing after it.
 */
class AnswerDrafts(store: DraftStore, private val owner: ReplicaKey) {
    private val slot = store.slots(owner)
    private val shown = mutableStateMapOf<String, DecisionDraft>()

    init {
        store.boxes().filter { (whose, box) -> whose == owner && isAnswerBox(box) }.forEach { (_, box, text) ->
            // Strict: an answer of another shape would come back with parts missing, so it is dropped.
            val draft = runCatching { Json.decodeFromString(DecisionDraft.serializer(), text) }.getOrNull()
            if (draft == null) slot(box).write(null) else shown[box.removePrefix(ANSWER_BOX)] = draft
        }
    }

    operator fun get(requestId: String): DecisionDraft? = shown[requestId]

    operator fun set(requestId: String, draft: DecisionDraft) {
        shown[requestId] = draft
        slot(ANSWER_BOX + requestId).write(Json.encodeToString(DecisionDraft.serializer(), draft))
    }

    fun remove(requestId: String) {
        shown.remove(requestId)
        slot(ANSWER_BOX + requestId).write(null)
    }

    /** The server has [sent]: it is no longer a draft, unless a newer one took its place. */
    fun answerTaken(requestId: String, sent: DecisionDraft) {
        if (shown[requestId] == sent) remove(requestId)
    }

    /**
     * Drops the answers to requests that [state] knows are no longer waiting: answered or withdrawn, here or
     * elsewhere. Only once the replica has caught up, and only a request it has: one it lacks may just not be
     * here yet. Nothing goes while a write of this phone is unconfirmed (a send, a reopen): until it is over,
     * what the server told and what is shown can each be wrong about the request.
     */
    fun settle(state: ReplicaState) {
        if (shown.isEmpty() || !state.caughtUp || state.key != owner || state.overlays.isNotEmpty()) return
        val requests = state.told.requests
        shown.keys.filter { requests[it]?.let { r -> r.state != AgentRequest.PENDING } == true }.forEach(::remove)
    }
}
