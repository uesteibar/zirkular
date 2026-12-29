package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.MovedToProject
import com.uesteibar.zirkular.api.MovePreview
import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.CreateViewBody
import com.uesteibar.zirkular.api.EpicPatch
import com.uesteibar.zirkular.api.ViewPatch
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.LinkArg
import com.uesteibar.zirkular.api.LinkRelation
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.MemberPatch
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.api.ProjectPatch
import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrenceRead
import com.uesteibar.zirkular.api.ResolveOutcome
import com.uesteibar.zirkular.api.ResolveRequestBody
import com.uesteibar.zirkular.api.Written
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.api.toIssuePatch
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * How long Undo is offered after an answer, counted from the tap: the same as the web (`UNDO_WINDOW_MS`).
 * The server holds a held answer a second longer (`HOLD_MS` in `src/apply/queue.rs`), so an Undo sent at the
 * last instant still finds it held. `tests/queue_api.rs` checks the three agree.
 */
const val UNDO_WINDOW_MS = 5_000L

/** A held answer is in the log by then, with time to spare. */
const val ASK_HELD_AFTER_MS = UNDO_WINDOW_MS + 5_000L

/** An `askHeldAfterMs` that never asks. For tests: any timeout, however long, passes on the clock of `runTest`. */
internal const val NEVER_ASK_HELD = Long.MAX_VALUE

/** How often the server must say `pending` before a held answer counts as taken back: a busy server may be late with it once. */
private const val PENDING_READS = 2

private const val HTTP_NOT_FOUND = 404

/** The server's word for a neighbour that is not there. */
private const val HTTP_UNPROCESSABLE = 422

private const val CLAIMED_CODE = "claimed"
private const val INVALID_CODE = "invalid"

/** What the person reads when an Undo cannot put an issue back: the server's own words are for agents. */
private fun notBackInWaiting(key: String) = "Could not put $key back in Waiting. Move it there with a note."

/** The server's own sentence for this can name a tool for agents (`release_issue`). */
private const val UNDO_CLAIMED = "The move cannot be undone while an issue in it is claimed"

/** On an event of a request: which one. */
internal val LogEvent.requestId: String get() = fields["id"]?.jsonPrimitive?.contentOrNull.orEmpty()

private fun LogEvent.answers(id: String): Boolean = kind == Kind.REQUEST_ANSWERED && requestId == id

/** An answer on its way: what the server said of it, and when its local copy goes. */
internal class HeldAnswer(private val request: String) {
    val accepted = CompletableDeferred<WriteResult<*>>()

    /** Taken back, by the Undo or on another device. */
    @Volatile
    var released = false

    val delivered: Delivered = { _, told, seen, _ ->
        released || told.requests[request]?.state != AgentRequest.PENDING || seen.any { it.answers(request) }
    }
}

/** A delete made here: what brings the thing back on the screen, and what the server said of the delete. */
private class Deleted(val back: List<LogEvent>) {
    val accepted = CompletableDeferred<WriteResult<*>>()
}

/** Hears of my answers that the server holds for the Undo: until it writes one, it still counts the request as pending. */
interface HeldAnswers {
    /** An answer went out in the workspace with this slug. */
    fun answerHeld(request: String, workspace: String)

    /** It did not reach the server, or the Undo took it back. */
    fun answerTakenBack(request: String)
}

/**
 * Optimistic write facade over [ReplicaStore] and [ZirkularApi].
 * Every write refuses immediately when offline, stages local overlay events on [ReplicaStore.state]
 * so the screen responds at once, sends the REST call, and rolls back with the server's message
 * if the server rejects it.
 */
class ReplicaWrites private constructor(
    private val store: ReplicaStore,
    private val api: ZirkularApi,
    private val held: HeldAnswers?,
    private val at: WorkspacePin?,
    private val localIds: AtomicLong,
    private val askHeldAfterMs: Long,
    /** Answers sent held whose overlay waits for the log, by request id: Undo releases it. */
    internal val heldAnswers: ConcurrentHashMap<String, HeldAnswer>,
    /** The deletes made here, for their Undo. */
    private val deleted: ConcurrentHashMap<About, Deleted>,
) {
    constructor(store: ReplicaStore, api: ZirkularApi, held: HeldAnswers? = null, askHeldAfterMs: Long = ASK_HELD_AFTER_MS) :
        this(store, api, held, null, AtomicLong(0), askHeldAfterMs, ConcurrentHashMap(), ConcurrentHashMap())

    /**
     * The writes of the workspace open now, for its pages and their toasts: whatever they send, an Undo too,
     * goes to this workspace also after a switch. These writes themselves follow the screen.
     */
    fun here(): ReplicaWrites {
        val pin = store.state.value.key?.let { WorkspacePin(it, store.activeSession()?.workspace?.slug) }
        return ReplicaWrites(store, api, held, pin, localIds, askHeldAfterMs, heldAnswers, deleted)
    }

    /** Who is writing here. */
    internal fun actorId(): String = store.activeSession()?.member?.id.orEmpty()

    /** What is known of the workspace these writes go to: nothing while another one is on screen. */
    fun view(): Replica = if (store.shows(at)) store.state.value.view else Replica.EMPTY

    // Every write goes through these two, so a new one belongs to its workspace by default.

    /**
     * [names]: the keys and ids the write is about and [local] does not say. With [after], the change shows at once but
     * is sent only once that earlier write lands, and is dropped if it was refused.
     */
    private suspend fun <T> commit(
        local: List<LogEvent>,
        names: List<String?> = emptyList(),
        after: (suspend () -> WriteResult<*>)? = null,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> {
        val about = names.filterNotNull()
        return if (after == null) store.commit(local, about, at, send) else store.commitAfter(after, local, about, at, send)
    }

    /**
     * Deletes [id]: gone from the screen at once, and until the log has brought the delete. [back] is what brings it back
     * at once, for the Undo.
     */
    private suspend fun delete(
        kind: String,
        id: String,
        local: List<LogEvent>,
        back: List<LogEvent>,
        request: suspend (Credentials) -> Unit,
    ): WriteResult<Unit> {
        val delete = Deleted(back)
        deleted[aboutHere(id)] = delete
        val by = actorId()
        val sent = try {
            commit(local, names = listOf(id)) { creds ->
                val delivered = try {
                    request(creds)
                    deletedBy(by, kind, id)
                } catch (e: ApiException) {
                    // Someone deleted it first, which meets the goal.
                    if (e.status != HTTP_NOT_FOUND) throw e
                    alreadyGone(kind, id)
                }
                WrittenOutcome(Unit, delivered = delivered)
            }
        } catch (e: CancellationException) {
            delete.accepted.cancel(e)
            throw e
        }
        delete.accepted.complete(sent)
        return sent
    }

    /** Restores [id]: back on the screen at once when it was deleted here, and sent once that delete is in. */
    private suspend fun <T> restore(id: String, send: suspend (Credentials) -> WrittenOutcome<T>): WriteResult<T> {
        val delete = deleted.remove(aboutHere(id))
        val local = delete?.back.orEmpty().map { it.copy(at = store.now()) }
        return commit(local, names = listOf(id), after = delete?.let { { it.accepted.await() } }, send = send)
    }

    private fun aboutHere(id: String) = About(at?.key ?: store.state.value.key, id)

    private suspend fun awaitBase(predicate: (Replica) -> Boolean) = store.awaitBase(at, predicate)

    /** Creates an issue, staging a provisional local issue in [ReplicaState.view] until the log confirms it. */
    suspend fun createIssue(input: NewIssue, sendKey: String? = null): WriteResult<Issue> {
        val replica = view()
        val project = replica.projects[input.projectId]
        val status = input.status ?: IssueStatus.Todo.wire
        val local = if (project != null) {
            val number = project.nextNumber
            val provisionalKey = "${project.key}-$number"
            val rank = topRank(replica, project.id, status)
            val payload = buildJsonObject {
                put("project_id", project.id)
                put("number", number)
                input.epicId?.let { put("epic_id", it) }
                put("title", input.title)
                put("description", input.description.orEmpty())
                put("status", status)
                input.assigneeId?.let { put("assignee_id", it) }
                input.dueDate?.let { put("due_date", it) }
                input.dueTime?.let { put("due_time", it) }
                input.dueTz?.let { put("due_tz", it) }
                dueMoment(input.dueDate, input.dueTime, input.dueTz)?.let { put("due_at", it) }
                input.complexity?.let { put("complexity", it) }
                input.labels?.let { list -> put("labels", JsonArray(list.map(::JsonPrimitive))) }
                put("rank", rank)
            }
            listOf(localEvent(actorId(), Kind.ISSUE_CREATED, provisionalKey, payload, store.now()))
        } else {
            emptyList()
        }

        // From now, not from when the request goes out: it may wait for its turn.
        val refusedFiles = api.nameFiles(input.files.orEmpty())
        val result = commit(local) { creds ->
            val created = api.createIssue(creds, input, sendKey)
            // Its real key comes with them: from now on it is that issue, whatever this device guessed.
            WrittenOutcome(created.issue, created.events, showsEvents = true)
        }
        // Only the server's own "no", which has a code, says for sure that nothing was made.
        if (result is WriteResult.Refused && result.code.isNotEmpty()) refusedFiles()
        return result
    }

    /**
     * Patches an issue optimistically (`title`, `description`, `status`, `assignee`, `epic`, the due date, `complexity`, `labels`, `pull_requests`, links).
     * With [after], the change shows at once but is sent only once that earlier write lands, and is dropped if it was refused.
     */
    suspend fun updateIssue(
        key: String,
        patch: IssuePatch,
        after: (suspend () -> WriteResult<*>)? = null,
        /** Sends there, whichever workspace is open by then: kept text only goes where it was typed. */
        to: Credentials? = null,
    ): WriteResult<Unit> {
        val issue = view().issues[key]
        val local = mutableListOf<LogEvent>()
        val actor = actorId()
        val now = store.now()
        // The server ranks the sub-issues by number and the parent last, so the parent ends on top.
        val closing = if (issue != null && patch.closeSubIssues == true) {
            closing(view(), key)
        } else {
            emptyList()
        }
        if (issue != null) {
            // The server cancels a new duplicate along with the link, so the screen does too.
            val canceling = patch.status == null &&
                patch.addLinks.orEmpty().any { it.relation == LinkRelation.DUPLICATE_OF } &&
                duplicateCancels(view(), issue, actor)
            val moved = if (canceling) IssueStatus.Canceled.wire else patch.status
            val delta = issueDelta(issue, patch.copy(status = moved))
            var shown = view()
            for (sub in closing) {
                local += localEvent(actor, Kind.ISSUE_UPDATED, sub.key, issueDelta(sub, IssuePatch(status = patch.status)), now)
                local += rankedEvent(sub.key, topRank(shown, sub.projectId, patch.status!!), now)
                shown = applyEvents(shown, local.takeLast(2))
            }
            if (delta.isNotEmpty()) local += localEvent(actor, Kind.ISSUE_UPDATED, key, delta, now)
            moved?.takeIf { it != issue.status }?.let { local += rankedEvent(key, topRank(shown, issue.projectId, it), now) }
            patch.addLinks?.forEach { arg ->
                local += linkEvent(actor, Kind.ISSUE_LINKED, toIssueLink(key, arg), now)
            }
            patch.removeLinks?.forEach { arg ->
                local += linkEvent(actor, Kind.ISSUE_UNLINKED, toIssueLink(key, arg), now)
            }
        }
        val ends = (patch.addLinks.orEmpty() + patch.removeLinks.orEmpty()).map { it.key }
        return commit(local, names = ends + key, after = after) { creds ->
            answered(api.updateIssue(to ?: creds, key, patch))
        }
    }

    /** What the server answered, and the thing it changed: with no event, the log is there once it shows the same. */
    private fun answered(written: Written): WrittenOutcome<Unit> =
        WrittenOutcome(Unit, written.events, foundDone(written.issue ?: written.project ?: written.epic))

    private fun rankedEvent(key: String, rank: String, now: Long) =
        localEvent(actorId(), Kind.ISSUE_RANKED, key, buildJsonObject { put("rank", rank) }, now)

    /**
     * Where [key] stands now and, when they close with it, its open sub-issues: for the Undo of what is about to move
     * them. From the top of the column down: a card goes back under the one above it, which is there by then.
     */
    fun standing(key: String, closeSubIssues: Boolean = false): List<Pair<String, CardPlace>> {
        val r = view()
        val moving = listOfNotNull(r.issues[key]) + if (closeSubIssues) closing(r, key) else emptyList()
        return moving.sortedWith(byRank).map { it.key to placeOf(r, it) }
    }

    /** The sub-issues that close with [key], in the order the server ranks them. */
    private fun closing(r: Replica, key: String): List<Issue> = closePlan(r, key, actorId()).close.sortedBy { it.number }

    /**
     * The Undo of a status change: the old status, beside the card it stood next to if one of the two is still there.
     * Back into Waiting it goes without a note, which the server takes for a short while from whoever moved the issue out;
     * when it wants one after all, the refusal says so for a person.
     */
    suspend fun undoStatus(key: String, place: CardPlace, after: (suspend () -> WriteResult<*>)? = null): WriteResult<Unit> {
        val r = view()
        val issue = r.issues[key]?.takeIf { it.status != place.status }
        val plan = issue?.let { planMove(r, key, wayBack(r, it, place)) }
        val beside = plan?.move?.takeIf { it.before != null || it.after != null }
        val now = store.now()
        val local = buildList {
            if (issue == null) return@buildList
            add(localEvent(actorId(), Kind.ISSUE_UPDATED, key, issueDelta(issue, IssuePatch(status = place.status)), now))
            plan?.rank?.let { add(rankedEvent(key, it, now)) }
        }
        val result = commit(local, names = listOf(key, beside?.before, beside?.after), after = after) { creds ->
            answered(if (beside == null) toStatus(creds, key, place.status) else toPlace(creds, key, beside, place.status))
        }
        val wantsNote = place.status == IssueStatus.Waiting.wire && result is WriteResult.Refused && result.code == INVALID_CODE
        return if (wantsNote) WriteResult.Refused(notBackInWaiting(key), offline = false, code = INVALID_CODE) else result
    }

    private suspend fun toStatus(creds: Credentials, key: String, status: String): Written =
        api.updateIssue(creds, key, IssuePatch(status = status))

    /** On top of its column when the neighbour has just left. */
    private suspend fun toPlace(creds: Credentials, key: String, move: MoveBody, status: String): Written = try {
        api.moveIssue(creds, key, move)
    } catch (e: ApiException) {
        if (e.status != HTTP_UNPROCESSABLE) throw e
        toStatus(creds, key, status)
    }

    /**
     * Moves an issue via [planMove] (`POST /api/issues/{key}/move` plus optional lane `PATCH`),
     * staging both status/lane changes and the predicted fractional rank.
     * Note: server ownership refusals (moving an issue assigned to an agent) roll back automatically
     * and return [WriteResult.Refused] carrying the server's message.
     */
    suspend fun moveIssue(key: String, drop: Drop, note: String? = null): WriteResult<Unit> {
        val replica = view()
        val issue = replica.issues[key] ?: return WriteResult.Refused("Issue $key not found")
        val plan = planMove(replica, key, drop) ?: return WriteResult.Ok(Unit, emptyList())

        val actor = actorId()
        val now = store.now()
        val local = mutableListOf<LogEvent>()
        val combinedPatch = IssuePatch(
            status = plan.move?.status,
            epicId = plan.patch?.epicId,
            assigneeId = plan.patch?.assigneeId,
        )
        val delta = issueDelta(issue, combinedPatch)
        if (delta.isNotEmpty()) {
            local += localEvent(actor, Kind.ISSUE_UPDATED, key, delta, now)
        }
        if (plan.move != null && plan.rank != null) {
            local += rankedEvent(key, plan.rank, now)
        }

        return commit(local, names = listOf(key, plan.move?.before, plan.move?.after)) { creds ->
            val moved = plan.move?.let { api.moveIssue(creds, key, if (note == null) it else it.copy(note = note)) }
            val laned = plan.patch?.let { api.updateIssue(creds, key, it.toIssuePatch()) }
            answered(Written(moved?.events.orEmpty() + laned?.events.orEmpty(), (laned ?: moved)?.issue))
        }
    }

    /**
     * Adds a comment optimistically (`Comment.local == true` until confirmed by the stream). [sendKey]: the same one
     * with the same content posts one comment, however often it is sent.
     */
    suspend fun addComment(
        key: String,
        body: String,
        attachments: List<String> = emptyList(),
        replyTo: String? = null,
        replyToAuthor: String? = null,
        sendKey: String? = null,
    ): WriteResult<Unit> {
        val localId = "local-${localIds.incrementAndGet()}"
        val payload = buildJsonObject {
            put("id", localId)
            put("body", body)
            put("mentions", JsonArray(emptyList()))
            if (attachments.isNotEmpty()) put("attachments", JsonArray(attachments.map(::JsonPrimitive)))
            replyTo?.let { put("reply_to", it) }
            replyToAuthor?.let { put("reply_to_author", it) }
        }
        val local = listOf(localEvent(actorId(), Kind.COMMENT_CREATED, key, payload, store.now()))
        return commit(local) { creds ->
            val written = api.comment(creds, key, body, attachments, replyTo, sendKey)
            WrittenOutcome(Unit, written.events)
        }
    }

    suspend fun addLink(issueKey: String, relation: String, targetKey: String): WriteResult<Unit> =
        updateIssue(issueKey, IssuePatch(addLinks = listOf(LinkArg(relation, targetKey))))

    suspend fun removeLink(issueKey: String, relation: String, targetKey: String): WriteResult<Unit> =
        updateIssue(issueKey, IssuePatch(removeLinks = listOf(LinkArg(relation, targetKey))))

    suspend fun releaseClaim(key: String): WriteResult<Unit> {
        val local = listOf(
            localEvent(actorId(), Kind.ISSUE_RELEASED, key, buildJsonObject { put("reason", "released") }, store.now()),
        )
        return commit(local, names = listOf(key)) { creds -> answered(api.releaseClaim(creds, key)) }
    }

    suspend fun pauseIssue(key: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.ISSUE_PAUSED, key, JsonObject(emptyMap()), store.now()))
        return commit(local, names = listOf(key)) { creds -> answered(api.pauseIssue(creds, key)) }
    }

    suspend fun resumeIssue(key: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.ISSUE_RESUMED, key, JsonObject(emptyMap()), store.now()))
        return commit(local, names = listOf(key)) { creds -> answered(api.resumeIssue(creds, key)) }
    }

    suspend fun deleteIssue(key: String): WriteResult<Unit> {
        val r = view()
        val issue = r.issues[key]
        val local = issue?.let {
            val payload = buildJsonObject {
                put("key", key)
                put("title", it.title)
                put("project_id", it.projectId)
            }
            localEvent(actorId(), Kind.ISSUE_DELETED, key, payload, store.now())
        }
        val back = issue?.let { restored(Kind.ISSUE_RESTORED, key, IssueSlice.serializer(), sliceOf(r, it)) }
        return delete(Kind.ISSUE_DELETED, key, listOfNotNull(local), listOfNotNull(back)) { api.deleteIssue(it, key) }
    }

    suspend fun restoreIssue(key: String): WriteResult<Issue> = restore(key) { creds ->
        val restored = api.restoreIssue(creds, key)
        WrittenOutcome(restored.issue, restored.events)
    }

    /** What the replica holds of an issue, in the shape `issue.restored` carries it. */
    private fun sliceOf(r: Replica, issue: Issue): IssueSlice = IssueSlice(
        issue = issue,
        comments = r.comments.values.flatten().filter { it.issueKey == issue.key },
        requests = r.requests.values.filter { it.issueKey == issue.key },
        links = r.links.filter { it.from == issue.key || it.to == issue.key },
        mentions = r.mentions.filter { it.from == issue.key || it.to == issue.key },
        files = r.files.values.filter { it.issueKey == issue.key },
    )

    private fun <T> restored(kind: String, issueKey: String?, shape: KSerializer<T>, thing: T): LogEvent =
        localEvent(actorId(), kind, issueKey, ZkJson.encodeToJsonElement(shape, thing).jsonObject, store.now())

    /** What taking [key] to [project] would move and leave behind. It writes nothing. */
    suspend fun movePreview(key: String, project: String): WriteResult<MovePreview> = commit(emptyList()) { creds ->
        WrittenOutcome(api.movePreview(creds, key, project))
    }

    /**
     * Takes [key] to another project. Not optimistic: the new key is the server's to give. It returns once the
     * replica has the new issue, so that a page can show it at once.
     */
    suspend fun moveToProject(key: String, project: String): WriteResult<MovedToProject> = commit(emptyList()) { creds ->
        val answer = api.moveToProject(creds, key, project)
        awaitBase { answer.issue.key in it.issues }
        WrittenOutcome(answer, answer.events)
    }

    /** Takes a move back by restoring the old [key]. */
    suspend fun undoMove(key: String): WriteResult<Issue> {
        val back = commit(emptyList()) { creds ->
            val restored = api.restoreIssue(creds, key)
            awaitBase { key in it.issues }
            WrittenOutcome(restored.issue, restored.events)
        }
        val claimed = back is WriteResult.Refused && back.code == CLAIMED_CODE
        return if (claimed) WriteResult.Refused(UNDO_CLAIMED, code = CLAIMED_CODE) else back
    }

    /**
     * Answers a request. With [hold] the answer goes out with `?hold=1`: the server accepts it at once and
     * writes it a few seconds later, so an Undo ([reopenRequest]) inside [UNDO_WINDOW_MS] drops it and leaves
     * nothing in the log. The request shows as answered here until the log has the answer, or until Undo took it
     * back.
     */
    suspend fun answerRequest(id: String, draft: AnswerDraft, hold: Boolean = false): WriteResult<AgentRequest> {
        val request = view().requests[id]
        val local = if (request != null) {
            val payload = buildJsonObject {
                put("id", id)
                if (draft.values.isNotEmpty()) put("values", draft.values)
                draft.words?.let { put("words", it) }
            }
            listOf(localEvent(actorId(), Kind.REQUEST_ANSWERED, request.issueKey, payload, store.now()))
        } else {
            emptyList()
        }
        if (!hold) {
            return commit(local) { creds ->
                val changed = api.answerRequest(creds, id, draft)
                WrittenOutcome(changed.request, changed.events)
            }
        }
        val creds = store.credentials(at)
        val workspace = creds?.workspace
        if (request?.to == actorId() && workspace != null) held?.answerHeld(id, workspace)
        val answer = HeldAnswer(id)
        heldAnswers[id] = answer
        val res = try {
            commit(local, names = listOf(id)) { creds ->
                val changed = api.answerRequest(creds, id, draft, hold = true)
                WrittenOutcome(changed.request, changed.events, answer.delivered, unwritten = true)
            }
        } catch (e: Throwable) {
            answer.accepted.cancel()
            release(id, answer)
            throw e
        }
        answer.accepted.complete(res)
        when {
            res is WriteResult.Refused -> release(id, answer)
            // With no local copy there is nothing to watch.
            request == null -> forget(id, answer)
            else -> store.scope.launch {
                askHeld(id, request.issueKey, creds, answer)
                forget(id, answer)
            }
        }
        return res
    }

    /** Only this answer's own entry: a newer answer to the same request keeps its own. */
    private fun forget(id: String, answer: HeldAnswer) = heldAnswers.remove(id, answer)

    /** The answer will not reach the log: its local copy goes. */
    private fun release(id: String, answer: HeldAnswer) {
        answer.released = true
        forget(id, answer)
        held?.answerTakenBack(id)
        store.resettle()
    }

    /** A held answer taken back on another device never reaches the log: past its time, the server says whether it stands. */
    private suspend fun askHeld(id: String, issueKey: String, creds: Credentials?, answer: HeldAnswer) {
        fun over(s: ReplicaState) = s.overlays.none { it.delivered === answer.delivered }
        if (creds == null) return
        if (askHeldAfterMs == NEVER_ASK_HELD) {
            store.state.first(::over)
            return
        }
        var pending = 0
        while (true) {
            if (withTimeoutOrNull(askHeldAfterMs) { store.state.first(::over) } != null) return
            val state = try {
                api.issueDetail(creds, issueKey).requests.find { it.id == id }?.state
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? ApiException)?.status == HTTP_NOT_FOUND) return release(id, answer)
                // It said nothing of the answer: ask again.
                continue
            }
            if (state != AgentRequest.PENDING || over(store.state.value)) return
            if (++pending == PENDING_READS) return release(id, answer)
        }
    }

    /**
     * Takes an answer back: the request is pending again. One still on its way goes like its Undo: the reopen goes out
     * once the server has the answer. Then the answer's local copy goes first and the reopen's after it, so the request
     * never shows answered again on its way to pending.
     */
    suspend fun reopenRequest(id: String): WriteResult<AgentRequest> {
        val request = view().requests[id]
        val local = request?.let {
            localEvent(actorId(), Kind.REQUEST_REOPENED, it.issueKey, buildJsonObject { put("id", id) }, store.now())
        }
        val answer = heldAnswers[id]
        return commit(listOfNotNull(local), names = listOf(id), after = answer?.let { { it.accepted.await() } }) { creds ->
            val changed = api.reopenRequest(creds, id)
            if (answer == null) held?.answerTakenBack(id) else release(id, answer)
            WrittenOutcome(changed.request, changed.events)
        }
    }

    /**
     * The Undo of a bundle's toast: takes back every answer in [sent] at once, each reopen going as
     * soon as its own answer is in. One after another, the last reopen of a long bundle could reach the
     * server after it wrote that answer, and the asker would read the answer and its reopening.
     * [onRefused] hears of a reopen the server refused.
     */
    suspend fun takeBackAnswers(
        sent: Map<String, Deferred<WriteResult<AgentRequest>>>,
        onRefused: (String) -> Unit,
    ) = coroutineScope {
        for ((id, answer) in sent) {
            launch {
                if (answer.await() is WriteResult.Ok) {
                    val res = reopenRequest(id)
                    if (res is WriteResult.Refused) onRefused(res.message)
                }
            }
        }
    }

    suspend fun resolveRequest(id: String, body: ResolveRequestBody): WriteResult<AgentRequest> {
        val request = view().requests[id]
        val local = if (request != null) {
            val payload = buildJsonObject {
                put("id", id)
                put("outcome", body.outcome)
                if (body.outcome == ResolveOutcome.WITHDRAWN) {
                    body.note?.let { put("reason", it) }
                } else {
                    body.note?.let { put("where", it) }
                    body.answer?.let { ans ->
                        put("answer", buildJsonObject {
                            if (ans.values.isNotEmpty()) put("values", ans.values)
                            ans.words?.let { put("words", it) }
                        })
                    }
                }
            }
            listOf(localEvent(actorId(), Kind.REQUEST_RESOLVED, request.issueKey, payload, store.now()))
        } else {
            emptyList()
        }
        return commit(local) { creds ->
            val changed = api.resolveRequest(creds, id, body)
            WrittenOutcome(changed.request, changed.events)
        }
    }

    suspend fun uploadFile(key: String, name: String, contentType: String, bytes: ByteArray): WriteResult<IssueFile> =
        commit(emptyList()) { creds ->
            val uploaded = api.uploadFile(creds, key, name, contentType, bytes)
            WrittenOutcome(uploaded.file, uploaded.events, showsEvents = true)
        }

    suspend fun uploadPendingFile(name: String, contentType: String, bytes: ByteArray): WriteResult<IssueFile> =
        commit(emptyList()) { creds ->
            val uploaded = api.uploadPendingFile(creds, name, contentType, bytes)
            WrittenOutcome(uploaded.file, uploaded.events, showsEvents = true)
        }

    /** Which of [ids] the server has no more. Ask writes made [here], or another workspace's answer counts. */
    suspend fun goneFiles(ids: Collection<String>): Set<String> {
        val creds = store.credentials(at) ?: return emptySet()
        return ids.filterTo(mutableSetOf()) { api.fileGone(creds, it) }
    }

    suspend fun removeFile(id: String): WriteResult<Unit> {
        val file = view().files[id]
        fun event(kind: String) = listOfNotNull(file?.let { restored(kind, it.issueKey, IssueFile.serializer(), it) })
        return delete(Kind.FILE_REMOVED, id, event(Kind.FILE_REMOVED), event(Kind.FILE_RESTORED)) { api.removeFile(it, id, attached = !file?.issueKey.isNullOrEmpty()) }
    }

    suspend fun restoreFile(id: String): WriteResult<IssueFile> = restore(id) { creds ->
        val restored = api.restoreFile(creds, id)
        WrittenOutcome(restored.file, restored.events)
    }

    suspend fun createEpic(projectId: String, name: String, description: String? = null, sendKey: String? = null): WriteResult<Epic> =
        commit(emptyList()) { creds ->
            val created = api.createEpic(creds, projectId, name, description, sendKey)
            WrittenOutcome(created.epic, created.events, showsEvents = true)
        }

    suspend fun updateEpic(id: String, patch: EpicPatch): WriteResult<Unit> {
        val epic = view().epics[id]
        val local = if (epic != null) {
            val payload = buildJsonObject {
                put("id", id)
                patch.name?.let { put("name", change(epic.name, it)) }
                patch.description?.let { put("description", change(epic.description, it)) }
                patch.archived?.let { put("archived", it) }
            }
            listOf(localEvent(actorId(), Kind.EPIC_UPDATED, null, payload, store.now()))
        } else {
            emptyList()
        }
        return commit(local) { creds ->
            answered(api.updateEpic(creds, id, patch))
        }
    }

    /** Its issues lose it at once and stay as they are. */
    suspend fun deleteEpic(id: String): WriteResult<Unit> {
        val r = view()
        val epic = r.epics[id]
        val members = r.issues.values.filter { it.epicId == id }
        fun setEpic(from: String?, to: String?) = members.map {
            localEvent(actorId(), Kind.ISSUE_UPDATED, it.key, buildJsonObject { put("epic", change(from, to)) }, store.now())
        }
        val payload = buildJsonObject {
            put("id", id)
            epic?.let { put("project_id", it.projectId) }
            put("name", epic?.name.orEmpty())
            put("issues", members.size)
        }
        val local = setEpic(id, null) + localEvent(actorId(), Kind.EPIC_DELETED, null, payload, store.now())
        val back = epic?.let { listOf(restored(Kind.EPIC_RESTORED, null, Epic.serializer(), it)) + setEpic(null, id) }
        return delete(Kind.EPIC_DELETED, id, local, back.orEmpty()) { api.deleteEpic(it, id) }
    }

    suspend fun restoreEpic(id: String): WriteResult<Unit> = restore(id) { creds ->
        WrittenOutcome(Unit, api.restoreEpic(creds, id).events)
    }

    // ---- Saved views ----

    suspend fun createView(
        projectId: String,
        name: String,
        filters: List<ViewFilter>,
        display: ViewDisplay,
        sendKey: String? = null,
    ): WriteResult<SavedView> = commit(emptyList()) { creds ->
        val made = api.createView(creds, projectId, CreateViewBody(name.trim(), filters, display), sendKey)
        WrittenOutcome(made.view, made.events, showsEvents = true)
    }

    /** Makes a copy of the view as it is saved, right after it. Answers once the copy is there. */
    suspend fun duplicateView(id: String): WriteResult<SavedView> {
        val view = view().views[id] ?: return WriteResult.Refused(VIEW_GONE)
        val isLast = projectViews(view(), view.projectId).last().id == id
        return commit(emptyList(), names = listOf(id)) { creds ->
            val made = api.createView(creds, view.projectId, CreateViewBody(copyName(view.name), view.filters, view.display))
            // The copy is made by now: one that cannot take its place stays at the end.
            val moved = if (isLast) null else try {
                api.updateView(creds, made.view.id, ViewPatch(after = id))
            } catch (_: ApiException) {
                null
            }
            WrittenOutcome(moved?.view ?: made.view, made.events + moved?.events.orEmpty(), showsEvents = true)
        }
    }

    suspend fun updateView(id: String, patch: ViewPatch): WriteResult<Unit> = updateView(id, patch, rank = null)

    /** Moves the view [by] places among its project's: -1 is one to the left. */
    suspend fun moveView(id: String, by: Int): WriteResult<Unit> {
        val view = view().views[id] ?: return WriteResult.Refused(VIEW_GONE)
        val row = projectViews(view(), view.projectId)
        val at = row.indexOf(view)
        val beside = row.getOrNull(at + by) ?: return WriteResult.Ok(Unit, emptyList())
        val beyond = row.getOrNull(at + 2 * by)
        val (lower, upper) = if (by < 0) beyond to beside else beside to beyond
        // Two views of one rank leave no place between them: the server finds one, and the log brings it.
        val rank = runCatching { between(lower?.rank, upper?.rank) }.getOrNull()
        return updateView(id, if (by < 0) ViewPatch(before = beside.id) else ViewPatch(after = beside.id), rank)
    }

    private suspend fun updateView(id: String, patch: ViewPatch, rank: String?): WriteResult<Unit> {
        val local = view().views[id]?.let { view ->
            val payload = buildJsonObject {
                put("id", id)
                patch.name?.let { put("name", change(view.name, it.trim())) }
                patch.filters?.let { put("filters", change(VIEW_FILTERS, view.filters, it)) }
                patch.display?.let { put("display", change(ViewDisplay.serializer(), view.display, it.over(view.display))) }
                rank?.let { put("rank", change(view.rank, it)) }
            }
            localEvent(actorId(), Kind.VIEW_UPDATED, null, payload, store.now())
        }
        return commit(listOfNotNull(local), names = listOf(id)) { creds ->
            val written = api.updateView(creds, id, patch)
            WrittenOutcome(Unit, written.events, foundDone(fieldsOf(written.view)))
        }
    }

    suspend fun deleteView(id: String): WriteResult<Unit> {
        val view = view().views[id] ?: return WriteResult.Refused(VIEW_GONE)
        fun event(kind: String) = listOf(restored(kind, null, SavedView.serializer(), view))
        return delete(Kind.VIEW_DELETED, id, event(Kind.VIEW_DELETED), event(Kind.VIEW_RESTORED)) { api.deleteView(it, id) }
    }

    suspend fun restoreView(id: String): WriteResult<Unit> = restore(id) { creds ->
        WrittenOutcome(Unit, api.restoreView(creds, id).events)
    }

    suspend fun createLabel(name: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.LABEL_CREATED, null, buildJsonObject { put("name", name) }, store.now()))
        return commit(local) { creds ->
            WrittenOutcome(Unit, api.createLabel(creds, name).events)
        }
    }

    suspend fun createProject(name: String, key: String): WriteResult<Project> = commit(emptyList()) { creds ->
        val created = api.createProject(creds, name, key)
        WrittenOutcome(created.project, created.events, showsEvents = true)
    }

    suspend fun updateProject(id: String, patch: ProjectPatch): WriteResult<Unit> {
        val project = view().projects[id]
        val actor = actorId()
        val now = store.now()
        val local = mutableListOf<LogEvent>()
        if (project != null) {
            if (patch.name != null || patch.icon != null) {
                val payload = buildJsonObject {
                    put("id", id)
                    patch.name?.let { put("name", change(project.name, it)) }
                    patch.icon?.let { put("icon", change(project.icon.orEmpty(), it)) }
                }
                local += localEvent(actor, Kind.PROJECT_UPDATED, null, payload, now)
            }
            patch.agentAccess?.let { access ->
                val payload = buildJsonObject {
                    put("id", id)
                    put("access", access)
                    patch.agents?.let { list -> put("agents", JsonArray(list.map(::JsonPrimitive))) }
                }
                local += localEvent(actor, Kind.PROJECT_AGENT_ACCESS, null, payload, now)
            }
            patch.invite?.forEach { member ->
                local += localEvent(actor, Kind.PROJECT_AGENT_INVITED, null, buildJsonObject { put("id", id); put("member", member) }, now)
            }
            patch.remove?.forEach { member ->
                local += localEvent(actor, Kind.PROJECT_AGENT_REMOVED, null, buildJsonObject { put("id", id); put("member", member) }, now)
            }
        }
        return commit(local) { creds ->
            answered(api.updateProject(creds, id, patch))
        }
    }

    suspend fun deleteProject(id: String): WriteResult<Unit> {
        val r = view()
        val project = r.projects[id]
        val issues = r.issues.values.filter { it.projectId == id }
        val payload = buildJsonObject {
            put("id", id)
            project?.let {
                put("key", it.key)
                put("name", it.name)
            }
            put("issues", issues.size)
        }
        val local = listOf(localEvent(actorId(), Kind.PROJECT_DELETED, null, payload, store.now()))
        val back = project?.let {
            val contents = ProjectRestored(id, it, r.epics.values.filter { e -> e.projectId == id }, issues.map { i -> sliceOf(r, i) }, projectViews(r, id))
            restored(Kind.PROJECT_RESTORED, null, ProjectRestored.serializer(), contents)
        }
        return delete(Kind.PROJECT_DELETED, id, local, listOfNotNull(back)) { api.deleteProject(it, id) }
    }

    suspend fun restoreProject(id: String): WriteResult<Unit> = restore(id) { creds ->
        WrittenOutcome(Unit, api.restoreProject(creds, id).events)
    }

    /**
     * Sets or clears the signed-in member's picture (`null` removes it): shown at once, sent at once.
     */
    suspend fun setMemberAvatar(memberId: String, dataUri: String?): WriteResult<Member> {
        val current = view().members[memberId]?.avatarImage
        if (current == dataUri) {
            val member = view().members[memberId]
            if (member != null) return WriteResult.Ok(member, emptyList())
        }
        val payload = buildJsonObject {
            put("id", memberId)
            put("avatar_image", buildJsonObject { put("to", dataUri.orEmpty()) })
        }
        val local = listOf(localEvent(actorId(), Kind.MEMBER_UPDATED, null, payload, store.now()))
        return commit(local) { creds ->
            val changed = api.updateMember(creds, memberId, MemberPatch(avatarImage = SetTo(dataUri)))
            WrittenOutcome(changed.member, changed.events, foundDone(fieldsOf(changed.member)))
        }
    }

    /** Takes a member out of the open [workspace] optimistically. */
    suspend fun removeMember(workspace: String, memberId: String): WriteResult<Member> {
        val local = listOf(
            localEvent(actorId(), Kind.WORKSPACE_MEMBER_REMOVED, null, buildJsonObject { put("member", memberId) }, store.now()),
        )
        return commit(local) { creds ->
            val changed = api.removeFromWorkspace(creds, workspace, memberId)
            WrittenOutcome(changed.member, changed.events)
        }
    }

    /**
     * One pick in the Allowed agents picker goes out at once, with a toast message and an Undo
     * handle that sends the inverse write right after the first settles.
     */
    fun pickAllowedAgent(scope: CoroutineScope, projectId: String, pick: String): UndoableWrite<Unit>? {
        val r = view()
        val project = r.projects[projectId] ?: return null
        val plan = planAgentPick(r, project, pick)
        val actor = actorId()
        val now = store.now()

        fun accessEvent(access: String, agents: List<String>) = localEvent(
            actor = actor,
            kind = Kind.PROJECT_AGENT_ACCESS,
            issueKey = null,
            payload = buildJsonObject {
                put("id", projectId)
                put("key", project.key)
                put("access", access)
                put("agents", JsonArray(agents.map(::JsonPrimitive)))
            },
            at = now,
        )

        val lostEvents = plan.lost.flatMap { agent ->
            val work = lostWork(r, projectId, agent.id)
            val unassigned = work.unassigned.map { key ->
                localEvent(
                    actor = actor,
                    kind = Kind.ISSUE_UPDATED,
                    issueKey = key,
                    payload = buildJsonObject { put("assignee", change(agent.id, null)) },
                    at = now,
                )
            }
            val released = (work.unassigned + work.released)
                .filter { key -> r.issues[key]?.claim?.member == agent.id }
                .map { key ->
                    localEvent(
                        actor = actor,
                        kind = Kind.ISSUE_RELEASED,
                        issueKey = key,
                        payload = buildJsonObject {
                            put("member", agent.id)
                            put("reason", "released")
                        },
                        at = now,
                    )
                }
            val withdrawn = work.withdrawn.map { request ->
                localEvent(
                    actor = actor,
                    kind = Kind.REQUEST_RESOLVED,
                    issueKey = request.issueKey,
                    payload = buildJsonObject {
                        put("id", request.id)
                        put("outcome", OUTCOME_WITHDRAWN)
                        put("reason", ASKER_GONE)
                    },
                    at = now,
                )
            }
            unassigned + released + withdrawn
        }

        val sent = scope.async {
            commit(listOf(accessEvent(plan.access, plan.agents)) + lostEvents) { creds ->
                answered(api.updateProject(creds, projectId, plan.body))
            }
        }
        val before = accessEvent(agentAccess(project), project.agents.orEmpty())
        val message = agentPickMessage(r, project, plan)
        return UndoableWrite(
            message = message,
            sent = sent,
            onUndo = { prior ->
                commit(listOf(before), after = { prior.await() }) { creds ->
                    answered(api.updateProject(creds, projectId, plan.undo))
                }
            },
        )
    }

    // ---- Recurrences ----

    /**
     * Makes a recurrence, or with `from_issue` makes that issue its first copy. Answers once the replica holds
     * it, so a screen that opens on it finds it.
     */
    suspend fun createRecurrence(projectId: String, body: NewRecurrence, sendKey: String? = null): WriteResult<RecurrenceRead> =
        commit(emptyList()) { creds ->
            ensureLabels(creds, body.labels.orEmpty())
            val answer = api.createRecurrence(creds, projectId, body, sendKey)
            if (answer.events.isEmpty()) awaitBase { answer.recurrence.id in it.recurrences }
            WrittenOutcome(answer.recurrence, answer.events, showsEvents = true)
        }

    /**
     * Shows the change at once and sends only what changed. [preview] is what the Repeat sheet read of a new
     * `text`, so its sentence shows before the server answers. The answer may leave its events to the log:
     * then the local change stays until the confirmed state shows it, so nothing flickers back.
     */
    suspend fun updateRecurrence(
        id: String,
        patch: RecurrencePatch,
        preview: RecurrencePreview? = null,
        /** As in [updateIssue]. With it the patch is sent even when the replica holds it already: it may be behind. */
        to: Credentials? = null,
    ): WriteResult<Unit> {
        val r = view().recurrences[id] ?: return WriteResult.Refused(RECURRENCE_GONE)
        val delta = recurrenceDelta(r, patch, preview)
        if (delta.size == 1 && to == null) return WriteResult.Ok(Unit, emptyList())
        val local = if (delta.size == 1) emptyList() else listOf(localEvent(actorId(), Kind.RECURRENCE_UPDATED, null, delta, store.now()))
        return commit(local, names = listOf(id)) { creds ->
            ensureLabels(to ?: creds, patch.labels.orEmpty())
            val answer = api.updateRecurrence(to ?: creds, id, patch)
            WrittenOutcome(Unit, answer.events, foundDone(fieldsOf(answer.recurrence.definition())))
        }
    }

    suspend fun setRecurrencePaused(id: String, paused: Boolean): WriteResult<Unit> =
        updateRecurrence(id, RecurrencePatch(paused = paused))

    /** It leaves every list and Daily at once and the DELETE goes out. Undo restores it, once the delete is in. */
    fun deleteRecurrence(scope: CoroutineScope, id: String): UndoableWrite<Unit>? {
        val r = view().recurrences[id] ?: return null
        val definition = ZkJson.encodeToJsonElement(Recurrence.serializer(), r).jsonObject
        val sent = scope.async {
            val gone = listOf(localEvent(actorId(), Kind.RECURRENCE_DELETED, null, definition, store.now()))
            val back = listOf(localEvent(actorId(), Kind.RECURRENCE_RESTORED, null, definition, store.now()))
            delete(Kind.RECURRENCE_DELETED, id, gone, back) { api.deleteRecurrence(it, id) }
        }
        return UndoableWrite(
            message = RECURRENCE_DELETED,
            sent = sent,
            onUndo = {
                restore(id) { creds -> WrittenOutcome(Unit, api.restoreRecurrence(creds, id).events) }
            },
        )
    }

    /** The labels a write names must exist: those the replica does not know are made first. */
    private suspend fun ensureLabels(creds: Credentials, names: List<String>) {
        for (name in names) {
            if (name in view().labels) continue
            try {
                api.createLabel(creds, name)
            } catch (e: ApiException) {
                // Made by someone else a moment ago: fine, use it.
                if (e.status != 409) throw e
            }
        }
    }

    private fun issueDelta(issue: Issue, patch: IssuePatch): JsonObject = buildJsonObject {
        patch.title?.takeIf { it != issue.title }?.let { put("title", change(issue.title, it)) }
        patch.description?.takeIf { it != issue.description }?.let { put("description", change(issue.description, it)) }
        patch.status?.takeIf { it != issue.status }?.let { put("status", change(issue.status, it)) }
        patch.assigneeId?.takeIf { it.value != issue.assigneeId }?.let { put("assignee", change(issue.assigneeId, it.value)) }
        patch.epicId?.takeIf { it.value != issue.epicId }?.let { put("epic", change(issue.epicId, it.value)) }
        dueDelta(issue, patch)
        patch.complexity?.takeIf { it.value != issue.complexity }?.let { put("complexity", change(issue.complexity, it.value)) }
        labelDelta(issue, patch)
        patch.pullRequests?.let { pr ->
            val next = (issue.pullRequests.filterNot { it in pr.remove } + pr.add.filterNot { it in issue.pullRequests })
            if (next != issue.pullRequests) put("pull_requests", changeList(issue.pullRequests, next))
        }
    }

    /** `from` and `to` for the activity line, and what is added and removed for whatever the issue has by then. */
    private fun JsonObjectBuilder.labelDelta(issue: Issue, patch: IssuePatch) {
        if (patch.addLabels == null && patch.removeLabels == null) return
        val change = buildJsonObject {
            patch.addLabels?.let { put("add", JsonArray(it.map(::JsonPrimitive))) }
            patch.removeLabels?.let { put("remove", JsonArray(it.map(::JsonPrimitive))) }
        }
        val next = labelsAfter(issue.labels, change)
        if (next != issue.labels) put("labels", JsonObject(changeList(issue.labels, next) + change))
    }

    /** The due date as the server will have it after [patch]: a time goes with its day, and its moment follows both. */
    private fun JsonObjectBuilder.dueDelta(issue: Issue, patch: IssuePatch) {
        val day = if (patch.dueDate != null) patch.dueDate.value else issue.dueDate
        val time = (if (patch.dueTime != null) patch.dueTime.value else issue.dueTime).takeIf { day != null }
        val zone = (if (patch.dueTz != null) patch.dueTz.value else issue.dueTz).takeIf { time != null }
        val same = day == issue.dueDate && time == issue.dueTime && zone == issue.dueTz
        val at = if (same) issue.dueAt else dueMoment(day, time, zone)
        if (day != issue.dueDate) put("due_date", change(issue.dueDate, day))
        if (time != issue.dueTime) put("due_time", change(issue.dueTime, time))
        if (zone != issue.dueTz) put("due_tz", change(issue.dueTz, zone))
        if (at != issue.dueAt) put("due_at", change(issue.dueAt, at))
    }

    /** Null too in a zone this device does not know: the day shows alone until the server's event tells the moment. */
    private fun dueMoment(day: String?, time: String?, zone: String?): Long? {
        val known = zone?.let(::zoneOrNull)
        return if (day != null && time != null && known != null) localMoment(day, time, known) else null
    }

    private fun change(from: String?, to: String?): JsonObject = change(JsonPrimitive(from), JsonPrimitive(to))

    private fun change(from: Long?, to: Long?): JsonObject = change(JsonPrimitive(from), JsonPrimitive(to))

    private fun <T> change(shape: KSerializer<T>, from: T, to: T): JsonObject = buildJsonObject {
        put("from", ZkJson.encodeToJsonElement(shape, from))
        put("to", ZkJson.encodeToJsonElement(shape, to))
    }

    private fun change(from: JsonPrimitive, to: JsonPrimitive): JsonObject = buildJsonObject {
        put("from", from)
        put("to", to)
    }

    private fun changeList(from: List<String>, to: List<String>): JsonObject = buildJsonObject {
        put("from", JsonArray(from.map(::JsonPrimitive)))
        put("to", JsonArray(to.map(::JsonPrimitive)))
    }

    private fun toIssueLink(issueKey: String, arg: LinkArg): IssueLink = when (arg.relation) {
        LinkRelation.BLOCKED_BY -> IssueLink(LinkKind.BLOCKS, from = arg.key, to = issueKey)
        LinkRelation.SUB_ISSUE -> IssueLink(LinkKind.PARENT, from = arg.key, to = issueKey)
        LinkRelation.BLOCKS -> IssueLink(LinkKind.BLOCKS, from = issueKey, to = arg.key)
        LinkRelation.DUPLICATE_OF -> IssueLink(LinkKind.DUPLICATE_OF, from = issueKey, to = arg.key)
        LinkRelation.PARENT -> IssueLink(LinkKind.PARENT, from = issueKey, to = arg.key)
        else -> IssueLink(LinkKind.RELATES, from = issueKey, to = arg.key)
    }

    private fun linkEvent(actor: String, kind: String, link: IssueLink, at: Long): LogEvent =
        localEvent(
            actor = actor,
            kind = kind,
            issueKey = link.from,
            payload = buildJsonObject {
                put("kind", link.kind)
                put("from", link.from)
                put("to", link.to)
            },
            at = at,
        )
}

/** What the Undo toast of a deleted recurring issue says, as the web's does. */
private const val RECURRENCE_DELETED = "Recurring issue deleted"

private const val VIEW_GONE = "This view was deleted"
private const val RECURRENCE_GONE = "This recurring issue is gone"

/** A write already in flight, paired with its toast message and a real inverse Undo write. */
class UndoableWrite<T>(
    val message: String,
    private val sent: Deferred<WriteResult<T>>,
    private val onUndo: suspend (Deferred<WriteResult<T>>) -> WriteResult<Unit>,
) {
    suspend fun await(): WriteResult<T> = sent.await()
    suspend fun undo(): WriteResult<Unit> = onUndo(sent)
}
