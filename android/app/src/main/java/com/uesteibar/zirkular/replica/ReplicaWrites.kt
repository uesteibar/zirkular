package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.MovedToProject
import com.uesteibar.zirkular.api.MovePreview
import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.EpicPatch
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
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.api.toIssuePatch
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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

/** How long an Undo waits for the local copy of a held answer to go. */
private const val HELD_RELEASE_MS = 1_000L

private const val CLAIMED_CODE = "claimed"
private const val INVALID_CODE = "invalid"

/** What the person reads when an Undo cannot put an issue back: the server's own words are for agents. */
private fun notBackInWaiting(key: String) = "Could not put $key back in Waiting. Move it there with a note."

/** The server's own sentence for this can name a tool for agents (`release_issue`). */
private const val UNDO_CLAIMED = "The move cannot be undone while an issue in it is claimed"

/** On an event of a request: which one. */
internal val LogEvent.requestId: String get() = fields["id"]?.jsonPrimitive?.contentOrNull.orEmpty()

private fun LogEvent.answers(id: String): Boolean = kind == Kind.REQUEST_ANSWERED && requestId == id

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
    /** Answers sent held whose overlay waits for the log, by request id: Undo releases it. */
    internal val heldAnswers: ConcurrentHashMap<String, CompletableDeferred<Unit>>,
) {
    constructor(store: ReplicaStore, api: ZirkularApi, held: HeldAnswers? = null) :
        this(store, api, held, null, AtomicLong(0), ConcurrentHashMap())

    /**
     * The writes of the workspace open now, for its pages and their toasts: whatever they send, an Undo too,
     * goes to this workspace also after a switch. These writes themselves follow the screen.
     */
    fun here(): ReplicaWrites {
        val pin = store.state.value.key?.let { WorkspacePin(it, store.activeSession()?.workspace?.slug) }
        return ReplicaWrites(store, api, held, pin, localIds, heldAnswers)
    }

    private fun actorId(): String = store.activeSession()?.member?.id.orEmpty()

    /** What is known of the workspace these writes go to: nothing while another one is on screen. */
    fun view(): Replica = if (store.shows(at)) store.state.value.view else Replica.EMPTY

    // Every write goes through these three, so a new one belongs to its workspace by default.
    private suspend fun <T> commit(
        local: List<LogEvent>,
        settle: (suspend () -> Unit)? = null,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> = store.commit(local, settle, at, send)

    private suspend fun <T> commitAfter(
        first: suspend () -> WriteResult<*>,
        local: List<LogEvent>,
        send: suspend (Credentials) -> WrittenOutcome<T>,
    ): WriteResult<T> = store.commitAfter(first, local, at, send)

    private suspend fun awaitBase(predicate: (Replica) -> Boolean) = store.awaitBase(at, predicate)

    /** Creates an issue, staging a provisional local issue in [ReplicaState.view] until the log confirms it. */
    suspend fun createIssue(input: NewIssue): WriteResult<Issue> {
        val replica = view()
        val project = replica.projects[input.projectId]
        val status = input.status ?: IssueStatus.Todo.wire
        val local = if (project != null) {
            val number = project.nextNumber
            val provisionalKey = "${project.key}-$number"
            val column = replica.issues.values
                .filter { it.projectId == project.id && it.status == status }
                .sortedWith(byRank)
            val rank = rankFor(column, Placement(), own = null) ?: "a0"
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

        return commit(local) { creds ->
            val created = api.createIssue(creds, input)
            WrittenOutcome(created.issue, created.events)
        }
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
        if (issue != null) {
            val delta = issueDelta(issue, patch)
            if (delta.isNotEmpty()) {
                local += localEvent(actor, Kind.ISSUE_UPDATED, key, delta, now)
            }
            patch.addLinks?.forEach { arg ->
                local += linkEvent(actor, Kind.ISSUE_LINKED, toIssueLink(key, arg), now)
            }
            patch.removeLinks?.forEach { arg ->
                local += linkEvent(actor, Kind.ISSUE_UNLINKED, toIssueLink(key, arg), now)
            }
        }
        val send: suspend (Credentials) -> WrittenOutcome<Unit> = { creds ->
            WrittenOutcome(Unit, api.updateIssue(to ?: creds, key, patch).events)
        }
        return if (after == null) commit(local, send = send) else commitAfter(after, local, send)
    }

    /**
     * The Undo of a status change. Back into Waiting it goes without a note, which the server takes for a short while
     * from whoever moved the issue out; when it wants one after all, the refusal says so for a person.
     */
    suspend fun undoStatus(key: String, status: String, after: (suspend () -> WriteResult<*>)? = null): WriteResult<Unit> {
        val result = updateIssue(key, IssuePatch(status = status), after)
        val wantsNote = status == IssueStatus.Waiting.wire && result is WriteResult.Refused && result.code == INVALID_CODE
        return if (wantsNote) WriteResult.Refused(notBackInWaiting(key), offline = false, code = INVALID_CODE) else result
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
            local += localEvent(actor, Kind.ISSUE_RANKED, key, buildJsonObject { put("rank", plan.rank) }, now)
        }

        return commit(local) { creds ->
            val events = mutableListOf<LogEvent>()
            plan.move?.let { move ->
                val body = if (note == null) move else move.copy(note = note)
                events += api.moveIssue(creds, key, body).events
            }
            plan.patch?.let { lane ->
                events += api.updateIssue(creds, key, lane.toIssuePatch()).events
            }
            WrittenOutcome(Unit, events)
        }
    }

    /** Adds a comment optimistically (`Comment.local == true` until confirmed by the stream). */
    suspend fun addComment(
        key: String,
        body: String,
        attachments: List<String> = emptyList(),
        replyTo: String? = null,
        replyToAuthor: String? = null,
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
            val written = api.comment(creds, key, body, attachments, replyTo)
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
        return commit(local) { creds ->
            WrittenOutcome(Unit, api.releaseClaim(creds, key).events)
        }
    }

    suspend fun pauseIssue(key: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.ISSUE_PAUSED, key, JsonObject(emptyMap()), store.now()))
        return commit(local) { creds ->
            WrittenOutcome(Unit, api.pauseIssue(creds, key).events)
        }
    }

    suspend fun resumeIssue(key: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.ISSUE_RESUMED, key, JsonObject(emptyMap()), store.now()))
        return commit(local) { creds ->
            WrittenOutcome(Unit, api.resumeIssue(creds, key).events)
        }
    }

    suspend fun deleteIssue(key: String): WriteResult<Unit> {
        val issue = view().issues[key]
        val local = if (issue != null) {
            val payload = buildJsonObject {
                put("key", key)
                put("title", issue.title)
                put("project_id", issue.projectId)
            }
            listOf(localEvent(actorId(), Kind.ISSUE_DELETED, key, payload, store.now()))
        } else {
            emptyList()
        }
        return commit(local) { creds ->
            deleteOrGone { api.deleteIssue(creds, key) }
            awaitBase { key !in it.issues }
            WrittenOutcome(Unit, emptyList())
        }
    }

    suspend fun restoreIssue(key: String): WriteResult<Issue> = commit(emptyList()) { creds ->
        val restored = api.restoreIssue(creds, key)
        WrittenOutcome(restored.issue, restored.events)
    }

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
        val workspace = store.credentials(at)?.workspace
        if (request?.to == actorId() && workspace != null) held?.answerHeld(id, workspace)
        val takenBack = CompletableDeferred<Unit>()
        heldAnswers[id] = takenBack
        // However the wait ends (the log has it, Undo, the timeout, cancellation), the entry goes with it.
        // Only this answer's own entry: a newer answer to the same request keeps its own.
        val forget = { heldAnswers.remove(id, takenBack) }
        val settled: suspend () -> Unit = {
            try {
                merge(
                    store.state.filter { it.base.requests[id]?.state != AgentRequest.PENDING }.map { },
                    flow { takenBack.await(); emit(Unit) },
                ).first()
            } finally {
                forget()
            }
        }
        val res = try {
            commit(local, settle = settled) { creds ->
                val changed = api.answerRequest(creds, id, draft, hold = true)
                WrittenOutcome(changed.request, changed.events)
            }
        } catch (e: Throwable) {
            forget()
            held?.answerTakenBack(id)
            throw e
        }
        // Refused, or accepted with no local copy to wait with: nothing will settle it.
        if (res is WriteResult.Refused || local.isEmpty()) forget()
        if (res is WriteResult.Refused) held?.answerTakenBack(id)
        return res
    }

    suspend fun reopenRequest(id: String): WriteResult<AgentRequest> {
        val request = view().requests[id]
        val local = if (request != null) {
            listOf(localEvent(actorId(), Kind.REQUEST_REOPENED, request.issueKey, buildJsonObject { put("id", id) }, store.now()))
        } else {
            emptyList()
        }
        return commit(local) { creds ->
            val changed = api.reopenRequest(creds, id)
            held?.answerTakenBack(id)
            // A held answer was dropped on the server: its local answer goes too, before this write's own
            // overlay does, so the request never flashes answered on its way back to pending.
            heldAnswers.remove(id)?.let { held ->
                held.complete(Unit)
                withTimeoutOrNull(HELD_RELEASE_MS) {
                    store.state.first { s -> s.overlays.none { o -> o.events.any { it.answers(id) } } }
                }
            }
            WrittenOutcome(changed.request, changed.events)
        }
    }

    /**
     * The Undo of a bundle's receipt: takes back every answer in [sent] at once, each reopen going as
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
            WrittenOutcome(uploaded.file, uploaded.events)
        }

    suspend fun uploadPendingFile(name: String, contentType: String, bytes: ByteArray): WriteResult<IssueFile> =
        commit(emptyList()) { creds ->
            val uploaded = api.uploadPendingFile(creds, name, contentType, bytes)
            WrittenOutcome(uploaded.file, uploaded.events)
        }

    suspend fun removeFile(id: String): WriteResult<Unit> {
        val file = view().files[id]
        val local = if (file != null) {
            val payload = buildJsonObject {
                put("id", file.id)
                put("issue_key", file.issueKey)
                file.commentId?.let { put("comment_id", it) }
                put("name", file.name)
                put("size", file.size)
                put("type", file.type)
                put("sha256", file.sha256)
                put("by", file.by)
                put("at", file.at)
            }
            listOf(localEvent(actorId(), Kind.FILE_REMOVED, file.issueKey, payload, store.now()))
        } else {
            emptyList()
        }
        return commit(local) { creds ->
            deleteOrGone { api.removeFile(creds, id) }
            awaitBase { id !in it.files }
            WrittenOutcome(Unit, emptyList())
        }
    }

    suspend fun restoreFile(id: String): WriteResult<IssueFile> = commit(emptyList()) { creds ->
        val restored = api.restoreFile(creds, id)
        WrittenOutcome(restored.file, restored.events)
    }

    suspend fun createEpic(projectId: String, name: String, description: String? = null): WriteResult<Epic> =
        commit(emptyList()) { creds ->
            val created = api.createEpic(creds, projectId, name, description)
            WrittenOutcome(created.epic, created.events)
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
            WrittenOutcome(Unit, api.updateEpic(creds, id, patch).events)
        }
    }

    suspend fun deleteEpic(id: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.EPIC_DELETED, null, buildJsonObject { put("id", id) }, store.now()))
        return commit(local) { creds ->
            deleteOrGone { api.deleteEpic(creds, id) }
            awaitBase { id !in it.epics }
            WrittenOutcome(Unit, emptyList())
        }
    }

    suspend fun restoreEpic(id: String): WriteResult<Unit> = commit(emptyList()) { creds ->
        WrittenOutcome(Unit, api.restoreEpic(creds, id).events)
    }

    suspend fun createLabel(name: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.LABEL_CREATED, null, buildJsonObject { put("name", name) }, store.now()))
        return commit(local) { creds ->
            WrittenOutcome(Unit, api.createLabel(creds, name).events)
        }
    }

    suspend fun createProject(name: String, key: String): WriteResult<Project> = commit(emptyList()) { creds ->
        val created = api.createProject(creds, name, key)
        WrittenOutcome(created.project, created.events)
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
            WrittenOutcome(Unit, api.updateProject(creds, id, patch).events)
        }
    }

    suspend fun deleteProject(id: String): WriteResult<Unit> {
        val local = listOf(localEvent(actorId(), Kind.PROJECT_DELETED, null, buildJsonObject { put("id", id) }, store.now()))
        return commit(local) { creds ->
            deleteOrGone { api.deleteProject(creds, id) }
            awaitBase { id !in it.projects }
            WrittenOutcome(Unit, emptyList())
        }
    }

    suspend fun restoreProject(id: String): WriteResult<Unit> = commit(emptyList()) { creds ->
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
            WrittenOutcome(changed.member, changed.events)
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
                WrittenOutcome(Unit, api.updateProject(creds, projectId, plan.body).events)
            }
        }
        val before = accessEvent(agentAccess(project), project.agents.orEmpty())
        val message = agentPickMessage(r, project, plan)
        return UndoableWrite(
            message = message,
            sent = sent,
            onUndo = { prior ->
                commitAfter(
                    first = { prior.await() },
                    local = listOf(before),
                ) { creds ->
                    WrittenOutcome(Unit, api.updateProject(creds, projectId, plan.undo).events)
                }
            },
        )
    }

    // ---- Recurrences ----

    /**
     * Makes a recurrence, or with `from_issue` makes that issue its first copy. Answers once the replica holds
     * it, so a screen that opens on it finds it.
     */
    suspend fun createRecurrence(projectId: String, body: NewRecurrence): WriteResult<RecurrenceRead> =
        commit(emptyList()) { creds ->
            ensureLabels(creds, body.labels.orEmpty())
            val answer = api.createRecurrence(creds, projectId, body)
            awaitBase { answer.recurrence.id in it.recurrences }
            WrittenOutcome(answer.recurrence, answer.events)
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
        return commit(local) { creds ->
            ensureLabels(to ?: creds, patch.labels.orEmpty())
            val answer = api.updateRecurrence(to ?: creds, id, patch)
            if (answer.events.isEmpty()) awaitBase { patch.shownIn(it.recurrences[id]) }
            WrittenOutcome(Unit, answer.events)
        }
    }

    suspend fun setRecurrencePaused(id: String, paused: Boolean): WriteResult<Unit> =
        updateRecurrence(id, RecurrencePatch(paused = paused))

    /** It leaves every list and Daily at once and the DELETE goes out. Undo restores it, once the delete is in. */
    fun deleteRecurrence(scope: CoroutineScope, id: String): UndoableWrite<Unit>? {
        val r = view().recurrences[id] ?: return null
        val definition = ZkJson.encodeToJsonElement(Recurrence.serializer(), r).jsonObject
        val sent = scope.async {
            commit(listOf(localEvent(actorId(), Kind.RECURRENCE_DELETED, null, definition, store.now()))) { creds ->
                deleteOrGone { api.deleteRecurrence(creds, id) }
                awaitBase { id !in it.recurrences }
                WrittenOutcome(Unit, emptyList())
            }
        }
        return UndoableWrite(
            message = RECURRENCE_DELETED,
            sent = sent,
            onUndo = { prior ->
                val local = listOf(localEvent(actorId(), Kind.RECURRENCE_RESTORED, null, definition, store.now()))
                commitAfter(first = { prior.await() }, local = local) { creds ->
                    val answer = api.restoreRecurrence(creds, id)
                    if (answer.events.isEmpty()) awaitBase { id in it.recurrences }
                    WrittenOutcome(Unit, answer.events)
                }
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

    private suspend fun deleteOrGone(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: ApiException) {
            if (e.status != 404) throw e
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
