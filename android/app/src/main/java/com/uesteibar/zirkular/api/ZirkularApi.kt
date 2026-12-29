package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.connect.PLATFORM
import com.uesteibar.zirkular.replica.MoveBody
import com.uesteibar.zirkular.replica.OFFLINE_WRITE_REASON
import com.uesteibar.zirkular.replica.Snapshot
import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** JSON as the server writes it: snake_case names, extra fields ignored. */
val ZkJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Zirkular's REST API for the phone. Signed-in calls send the device token as
 * `Authorization: Bearer zkd_…`; when one of them answers 401 the token is no longer good,
 * and [onUnauthorized] runs with the credentials that failed before the error is thrown.
 *
 * Every call names the workspace its [Credentials] carry, except those about the account
 * ([Credentials.account]).
 */
class ZirkularApi(
    private val http: OkHttpClient,
    private val onUnauthorized: (Credentials) -> Unit = {},
) {
    /** The files that creates going out name, and how many creates name each. */
    private val named = ConcurrentHashMap<String, Int>()

    /**
     * A create that names [files] is on its way: they are not to be deleted, or the server refuses it. Call the result
     * only when the create was refused. Otherwise it made its issue, or may yet: a file left over expires on the server.
     */
    fun nameFiles(files: List<String>): () -> Unit {
        files.forEach { named.merge(it, 1, Int::plus) }
        return { files.forEach { named.computeIfPresent(it) { _, creates -> (creates - 1).takeIf { left -> left > 0 } } } }
    }

    /** Trades a one-time code from the web's "Connect a phone" for a device token. */
    suspend fun pair(server: String, code: String, name: String, platform: String = PLATFORM): DeviceSession =
        session(server, post("$server/api/devices/pair", PairBody(code, name, platform), PairBody.serializer()))

    /** Trades an email and password for a device token, without opening a browser session. */
    suspend fun login(server: String, email: String, password: String, name: String, platform: String = PLATFORM): DeviceSession =
        session(server, post("$server/api/devices/login", LoginBody(email, password, name, platform), LoginBody.serializer()))

    /** Whether anybody can make an account on this server. */
    suspend fun signupOpen(server: String): Boolean =
        ZkJson.decodeFromString(SignupState.serializer(), call(Request.Builder().url("$server$SIGNUP").build(), signedIn = null)).open

    /** Makes an account, with a workspace of its own, and answers that workspace's slug. [login] comes next. */
    suspend fun signUp(server: String, name: String, email: String, password: String): String {
        val request = post("$server$SIGNUP", SignupBody(name, email, password), SignupBody.serializer())
        return ZkJson.decodeFromString(SignedUp.serializer(), call(request, signedIn = null)).workspace
    }

    /** Who this device signs in as, and the workspaces they are in. */
    suspend fun me(credentials: Credentials): Me {
        val text = signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/me").get())
        return Me(
            member = ZkJson.decodeFromString(Member.serializer(), text),
            workspaces = ZkJson.decodeFromString(MyWorkspacesBody.serializer(), text).workspaces,
        )
    }

    /** How much waits for the member in each of their workspaces. */
    suspend fun workspacesWaiting(credentials: Credentials): List<WorkspaceWaiting> =
        ZkJson.decodeFromString(
            ListSerializer(WorkspaceWaiting.serializer()),
            signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/me/workspaces").get()),
        )

    /** Revokes this device's token on the server. */
    suspend fun signOut(credentials: Credentials) {
        signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/devices/current").delete())
    }

    /** Full viewer-filtered replica snapshot (`GET /api/snapshot`). */
    suspend fun snapshot(credentials: Credentials): Snapshot =
        ZkJson.decodeFromString(
            Snapshot.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/snapshot").get()),
        )

    /** One issue with its comments, requests, attachments and full history (`GET /api/issues/{key}`). */
    suspend fun issueDetail(credentials: Credentials, key: String): IssueDetail =
        ZkJson.decodeFromString(
            IssueDetail.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/issues/${pathPart(key)}").get()),
        )

    // ---- Issues ----

    // The creates and uploadFile always carry a key, so a resend writes nothing (law 40): one of their own,
    // unless the caller keeps one for its text.

    suspend fun createIssue(credentials: Credentials, body: NewIssue, idempotencyKey: String? = null): CreatedIssue =
        postSignedIn(credentials, "/api/issues", body, NewIssue.serializer(), CreatedIssue.serializer(), idempotencyKey ?: newKey())

    suspend fun updateIssue(credentials: Credentials, key: String, patch: IssuePatch): Written =
        patchJsonSignedIn(credentials, "/api/issues/${pathPart(key)}", patch.toJsonObject(), Written.serializer())

    suspend fun moveIssue(credentials: Credentials, key: String, body: MoveBody): Written =
        postSignedIn(credentials, "/api/issues/${pathPart(key)}/move", body, MoveBody.serializer(), Written.serializer())

    /** What taking [key] to [project] would move and leave behind. It writes nothing. */
    suspend fun movePreview(credentials: Credentials, key: String, project: String): MovePreview {
        val url = "${credentials.server}/api/issues/${pathPart(key)}/move?project=${queryPart(project)}"
        return ZkJson.decodeFromString(MovePreview.serializer(), signedIn(credentials, Request.Builder().url(url).get()))
    }

    suspend fun moveToProject(credentials: Credentials, key: String, project: String): MovedToProject =
        postSignedIn(
            credentials,
            "/api/issues/${pathPart(key)}/move",
            MoveToProjectBody(project),
            MoveToProjectBody.serializer(),
            MovedToProject.serializer(),
        )

    suspend fun deleteIssue(credentials: Credentials, key: String) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/issues/${pathPart(key)}").delete())
    }

    suspend fun restoreIssue(credentials: Credentials, key: String): CreatedIssue =
        postEmptySignedIn(credentials, "/api/issues/${pathPart(key)}/restore", CreatedIssue.serializer())

    suspend fun pauseIssue(credentials: Credentials, key: String): Written =
        postEmptySignedIn(credentials, "/api/issues/${pathPart(key)}/pause", Written.serializer())

    suspend fun resumeIssue(credentials: Credentials, key: String): Written =
        postEmptySignedIn(credentials, "/api/issues/${pathPart(key)}/resume", Written.serializer())

    suspend fun releaseClaim(credentials: Credentials, key: String): Written =
        ZkJson.decodeFromString(
            Written.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/issues/${pathPart(key)}/claim").delete()),
        )

    // ---- Comments ----

    suspend fun comment(
        credentials: Credentials,
        key: String,
        body: String,
        attachments: List<String> = emptyList(),
        replyTo: String? = null,
        idempotencyKey: String? = null,
    ): Written {
        val comment = CommentBody(
            body = body,
            attachments = attachments.takeIf { it.isNotEmpty() },
            replyTo = replyTo,
        )
        val request = post("${credentials.server}/api/issues/${pathPart(key)}/comments", comment, CommentBody.serializer()).newBuilder()
        idempotencyKey?.let { request.header(IDEMPOTENCY_KEY, it) }
        return ZkJson.decodeFromString(Written.serializer(), signedIn(credentials, request))
    }


    // ---- Requests ----

    /**
     * [hold] sends `?hold=1`: the server keeps the answer out of the log for a few seconds, so a reopen in that
     * time leaves no trace. The body is the same as a direct answer's.
     */
    suspend fun answerRequest(credentials: Credentials, id: String, body: AnswerDraft, hold: Boolean = false): ChangedRequest =
        postSignedIn(
            credentials,
            "/api/requests/${pathPart(id)}/answer" + if (hold) "?hold=1" else "",
            body,
            AnswerDraft.serializer(),
            ChangedRequest.serializer(),
        )

    suspend fun reopenRequest(credentials: Credentials, id: String): ChangedRequest =
        postEmptySignedIn(credentials, "/api/requests/${pathPart(id)}/reopen", ChangedRequest.serializer())

    suspend fun resolveRequest(credentials: Credentials, id: String, body: ResolveRequestBody): ChangedRequest =
        postSignedIn(
            credentials,
            "/api/requests/${pathPart(id)}/resolve",
            body,
            ResolveRequestBody.serializer(),
            ChangedRequest.serializer(),
        )

    /** Short-lived ticket URL for a sandboxed HTML demo (`POST /api/attachments/{id}/ticket`). */
    suspend fun demoTicket(credentials: Credentials, attachmentId: String): DemoTicket =
        postEmptySignedIn(credentials, "/api/attachments/${pathPart(attachmentId)}/ticket", DemoTicket.serializer())

    // ---- Mentions inbox ----

    /** Mentions and replies addressed to the signed-in human (`GET /api/me/inbox`). */
    suspend fun inbox(credentials: Credentials): List<InboxRow> =
        ZkJson.decodeFromString(
            InboxRowsBody.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/me/inbox").get()),
        ).rows

    /** Sets read and archive marks on one or more issues (`POST /api/me/inbox/marks`). */
    suspend fun markInbox(credentials: Credentials, marks: List<InboxMark>): MarkedInbox =
        postSignedIn(
            credentials,
            "/api/me/inbox/marks",
            MarkInboxBody(marks),
            MarkInboxBody.serializer(),
            MarkedInbox.serializer(),
        )

    // ---- Files ----

    suspend fun uploadFile(
        credentials: Credentials,
        key: String,
        name: String,
        contentType: String,
        bytes: ByteArray,
    ): UploadedFile = uploadRaw(credentials, "/api/issues/${pathPart(key)}/files?name=${queryPart(name)}", contentType, bytes, newKey())

    suspend fun uploadPendingFile(
        credentials: Credentials,
        name: String,
        contentType: String,
        bytes: ByteArray,
    ): UploadedFile {
        val text = uploadRawText(credentials, "/api/files?name=${queryPart(name)}", contentType, bytes)
        val pending = ZkJson.decodeFromString(UploadedPending.serializer(), text)
        return UploadedFile(pending.file.asFile(), pending.events)
    }

    /**
     * The only DELETE of a file. It sends nothing for one a create names ([nameFiles]), unless it is [attached]: taken
     * off the issue that has it.
     */
    suspend fun removeFile(credentials: Credentials, id: String, attached: Boolean = false) {
        if (!attached && id in named.keys) return
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/files/${pathPart(id)}").delete())
    }

    /** True only when the server says it has no such file: any other answer, or none, is not that. */
    suspend fun fileGone(credentials: Credentials, id: String): Boolean = try {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/files/${pathPart(id)}/file").head())
        false
    } catch (e: ApiException) {
        e.status == 404
    } catch (e: IOException) {
        false
    }

    suspend fun restoreFile(credentials: Credentials, id: String): UploadedFile =
        postEmptySignedIn(credentials, "/api/files/${pathPart(id)}/restore", UploadedFile.serializer())

    // ---- Epics ----

    suspend fun createEpic(
        credentials: Credentials,
        projectId: String,
        name: String,
        description: String? = null,
        idempotencyKey: String? = null,
    ): CreatedEpic = postSignedIn(
        credentials,
        "/api/projects/${pathPart(projectId)}/epics",
        CreateEpicBody(name, description),
        CreateEpicBody.serializer(),
        CreatedEpic.serializer(),
        idempotencyKey ?: newKey(),
    )

    suspend fun updateEpic(credentials: Credentials, id: String, body: EpicPatch): Written =
        patchSignedIn(credentials, "/api/epics/${pathPart(id)}", body, EpicPatch.serializer(), Written.serializer())

    suspend fun deleteEpic(credentials: Credentials, id: String) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/epics/${pathPart(id)}").delete())
    }

    suspend fun restoreEpic(credentials: Credentials, id: String): Written =
        postEmptySignedIn(credentials, "/api/epics/${pathPart(id)}/restore", Written.serializer())

    // ---- Saved views ----

    internal suspend fun createView(credentials: Credentials, projectId: String, body: CreateViewBody, idempotencyKey: String? = null): WrittenView =
        postSignedIn(
            credentials,
            "/api/projects/${pathPart(projectId)}/views",
            body,
            CreateViewBody.serializer(),
            WrittenView.serializer(),
            idempotencyKey ?: newKey(),
        )

    suspend fun updateView(credentials: Credentials, id: String, body: ViewPatch): WrittenView =
        patchSignedIn(credentials, "/api/views/${pathPart(id)}", body, ViewPatch.serializer(), WrittenView.serializer())

    suspend fun deleteView(credentials: Credentials, id: String) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/views/${pathPart(id)}").delete())
    }

    suspend fun restoreView(credentials: Credentials, id: String): WrittenView =
        postEmptySignedIn(credentials, "/api/views/${pathPart(id)}/restore", WrittenView.serializer())

    // ---- Recurrences ----

    /** Reads a rule without storing it; a rule it cannot read answers 400 with what works. */
    suspend fun previewRecurrence(credentials: Credentials, body: RecurrencePreviewBody): RecurrencePreview =
        postSignedIn(credentials, "/api/recurrences/preview", body, RecurrencePreviewBody.serializer(), RecurrencePreview.serializer())

    /** A project's recurrences, newest first. */
    suspend fun recurrences(credentials: Credentials, projectId: String): List<RecurrenceRead> =
        ZkJson.decodeFromString(
            RecurrencesBody.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/projects/${pathPart(projectId)}/recurrences").get()),
        ).recurrences

    suspend fun recurrence(credentials: Credentials, id: String): RecurrenceDetail =
        ZkJson.decodeFromString(
            RecurrenceDetail.serializer(),
            signedIn(credentials, Request.Builder().url("${credentials.server}/api/recurrences/${pathPart(id)}").get()),
        )

    suspend fun createRecurrence(credentials: Credentials, projectId: String, body: NewRecurrence, idempotencyKey: String? = null): RecurrenceWritten =
        postSignedIn(
            credentials,
            "/api/projects/${pathPart(projectId)}/recurrences",
            body,
            NewRecurrence.serializer(),
            RecurrenceWritten.serializer(),
            idempotencyKey ?: newKey(),
        )

    suspend fun updateRecurrence(credentials: Credentials, id: String, patch: RecurrencePatch): RecurrenceWritten =
        patchJsonSignedIn(credentials, "/api/recurrences/${pathPart(id)}", patch.toJsonObject(), RecurrenceWritten.serializer())

    /** Answers a bare 200: everyone learns of it from the log. */
    suspend fun deleteRecurrence(credentials: Credentials, id: String) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/recurrences/${pathPart(id)}").delete())
    }

    suspend fun restoreRecurrence(credentials: Credentials, id: String): RecurrenceWritten =
        postEmptySignedIn(credentials, "/api/recurrences/${pathPart(id)}/restore", RecurrenceWritten.serializer())

    /** The periods not created yet between two days, inclusive, at most 62 days apart; every project's without [projectId]. */
    suspend fun occurrences(credentials: Credentials, from: String, to: String, projectId: String? = null): List<Occurrence> {
        val project = projectId?.let { "&project=${queryPart(it)}" }.orEmpty()
        val url = "${credentials.server}/api/occurrences?from=${queryPart(from)}&to=${queryPart(to)}$project"
        return ZkJson.decodeFromString(OccurrencesBody.serializer(), signedIn(credentials, Request.Builder().url(url).get())).occurrences
    }

    // ---- Pulse ----

    /** What happened in a period, in sentences the server writes. */
    suspend fun pulse(credentials: Credentials, query: PulseQuery): PulseAnswer {
        val url = "${credentials.server}/api/pulse".toHttpUrl().newBuilder()
            .addQueryParameter("since", query.since)
            .addQueryParameter("tz", query.tz)
        if (query.projects.isNotEmpty()) url.addQueryParameter("projects", query.projects.joinToString(","))
        if (query.members.isNotEmpty()) url.addQueryParameter("members", query.members.joinToString(","))
        return ZkJson.decodeFromString(PulseAnswer.serializer(), signedIn(credentials, Request.Builder().url(url.build()).get()))
    }

    // ---- Labels ----

    suspend fun createLabel(credentials: Credentials, name: String): Written =
        postSignedIn(credentials, "/api/labels", CreateLabelBody(name), CreateLabelBody.serializer(), Written.serializer())

    // ---- Projects ----

    suspend fun createProject(credentials: Credentials, name: String, key: String): CreatedProject =
        postSignedIn(
            credentials,
            "/api/projects",
            CreateProjectBody(name, key),
            CreateProjectBody.serializer(),
            CreatedProject.serializer(),
        )

    suspend fun updateProject(credentials: Credentials, id: String, body: ProjectPatch): Written =
        patchSignedIn(credentials, "/api/projects/${pathPart(id)}", body, ProjectPatch.serializer(), Written.serializer())

    suspend fun deleteProject(credentials: Credentials, id: String) {
        signedIn(credentials, Request.Builder().url("${credentials.server}/api/projects/${pathPart(id)}").delete())
    }

    suspend fun restoreProject(credentials: Credentials, id: String): Written =
        postEmptySignedIn(credentials, "/api/projects/${pathPart(id)}/restore", Written.serializer())

    /** Moves a shared project to the workspace [to], out of the one the credentials name. */
    suspend fun transferProject(credentials: Credentials, id: String, to: String): Written =
        postSignedIn(
            credentials,
            "/api/projects/${pathPart(id)}/transfer",
            TransferBody(to),
            TransferBody.serializer(),
            Written.serializer(),
        )

    // ---- Workspaces: each call names its workspace in the path, whichever one is open ----

    suspend fun createWorkspace(credentials: Credentials, name: String, slug: String): Workspace =
        postSignedIn(
            credentials.account,
            WORKSPACES,
            WorkspaceBody(name, slug),
            WorkspaceBody.serializer(),
            ChangedWorkspace.serializer(),
        ).workspace

    suspend fun updateWorkspace(credentials: Credentials, workspace: String, name: String, slug: String): Workspace =
        patchSignedIn(
            credentials.account,
            "$WORKSPACES/${pathPart(workspace)}",
            WorkspaceBody(name, slug),
            WorkspaceBody.serializer(),
            ChangedWorkspace.serializer(),
        ).workspace

    /** Gives a workspace a picture, a `data:` URI; null takes it away, so it is sent as null and not left out. */
    suspend fun setWorkspacePicture(credentials: Credentials, workspace: String, picture: String?): Workspace =
        patchJsonSignedIn(
            credentials.account,
            "$WORKSPACES/${pathPart(workspace)}",
            JsonObject(mapOf("avatar_image" to JsonPrimitive(picture))),
            ChangedWorkspace.serializer(),
        ).workspace

    suspend fun deleteWorkspace(credentials: Credentials, workspace: String) {
        signedIn(credentials.account, Request.Builder().url("${credentials.server}$WORKSPACES/${pathPart(workspace)}").delete())
    }

    /** Brings back a workspace deleted in the last ten minutes, with everyone who was in it. */
    suspend fun restoreWorkspace(credentials: Credentials, workspace: String): Workspace =
        postEmptySignedIn(
            credentials.account,
            "$WORKSPACES/${pathPart(workspace)}/restore",
            ChangedWorkspace.serializer(),
        ).workspace

    /** [role] is a [WorkspaceRole]. */
    suspend fun setWorkspaceRole(credentials: Credentials, workspace: String, memberId: String, role: String): Workspace =
        patchSignedIn(
            credentials.account,
            "$WORKSPACES/${pathPart(workspace)}/members/${pathPart(memberId)}",
            WorkspaceRoleBody(role),
            WorkspaceRoleBody.serializer(),
            ChangedWorkspace.serializer(),
        ).workspace

    suspend fun removeFromWorkspace(credentials: Credentials, workspace: String, memberId: String): ChangedMember =
        ZkJson.decodeFromString(
            ChangedMember.serializer(),
            signedIn(
                credentials.account,
                Request.Builder()
                    .url("${credentials.server}$WORKSPACES/${pathPart(workspace)}/members/${pathPart(memberId)}")
                    .delete(),
            ),
        )

    /** Everyone in a workspace, which need not be the open one. */
    suspend fun membersOf(credentials: Credentials, workspace: String): List<Member> =
        ZkJson.decodeFromString(
            ListSerializer(Member.serializer()),
            signedIn(credentials.copy(workspace = workspace), Request.Builder().url("${credentials.server}/api/members").get()),
        )

    // ---- Members, devices, connect & invite ----

    suspend fun updateMember(credentials: Credentials, id: String, patch: MemberPatch): ChangedMember =
        patchJsonSignedIn(credentials.account, "/api/members/${pathPart(id)}", patch.toJsonObject(), ChangedMember.serializer())



    suspend fun devices(credentials: Credentials): List<Device> =
        ZkJson.decodeFromString(
            DevicesBody.serializer(),
            signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/devices").get()),
        ).devices

    // ---- Push and notification settings ----

    /** Registers this phone's push endpoint and keys (`PUT /api/devices/current/push`). */
    suspend fun putPush(credentials: Credentials, subscription: PushSubscription) {
        signedIn(
            credentials.account,
            Request.Builder().url("${credentials.server}/api/devices/current/push")
                .put(json(ZkJson.encodeToString(PushSubscription.serializer(), subscription))),
        )
    }

    /** Stops pushes to this phone (`DELETE /api/devices/current/push`). */
    suspend fun deletePush(credentials: Credentials) {
        signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/devices/current/push").delete())
    }

    /** What this person is notified about, the same on all their devices (`GET /api/me/notifications`). */
    suspend fun notificationSettings(credentials: Credentials): NotificationSettings =
        ZkJson.decodeFromString(
            NotificationSettings.serializer(),
            signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/me/notifications").get()),
        )

    suspend fun patchNotificationSettings(credentials: Credentials, patch: NotificationSettingsPatch): NotificationSettings =
        patchJsonSignedIn(credentials.account, "/api/me/notifications", patch.toJsonObject(), NotificationSettings.serializer())

    suspend fun revokeDevice(credentials: Credentials, id: String) {
        signedIn(credentials.account, Request.Builder().url("${credentials.server}/api/devices/${pathPart(id)}").delete())
    }

    suspend fun createPairingCode(credentials: Credentials): PairingCode =
        postEmptySignedIn(credentials.account, "/api/devices/pairing-codes", PairingCode.serializer())

    suspend fun createConnectCode(credentials: Credentials): ConnectCode =
        postEmptySignedIn(credentials, "/api/connect-codes", ConnectCode.serializer())

    suspend fun createInvite(credentials: Credentials): CreatedInvite =
        postEmptySignedIn(credentials, "/api/invites", CreatedInvite.serializer())

    private suspend fun <Req, Res> postSignedIn(
        credentials: Credentials,
        path: String,
        body: Req,
        reqSerializer: KSerializer<Req>,
        resSerializer: KSerializer<Res>,
        idempotencyKey: String? = null,
    ): Res {
        val request = Request.Builder().url("${credentials.server}$path").post(json(ZkJson.encodeToString(reqSerializer, body)))
        idempotencyKey?.let { request.header(IDEMPOTENCY_KEY, it) }
        val text = signedIn(credentials, request)
        return ZkJson.decodeFromString(resSerializer, text)
    }

    private suspend fun <Res> postEmptySignedIn(
        credentials: Credentials,
        path: String,
        resSerializer: KSerializer<Res>,
    ): Res {
        val text = signedIn(credentials, Request.Builder().url("${credentials.server}$path").post(json("{}")))
        return ZkJson.decodeFromString(resSerializer, text)
    }

    private suspend fun <Req, Res> patchSignedIn(
        credentials: Credentials,
        path: String,
        body: Req,
        reqSerializer: KSerializer<Req>,
        resSerializer: KSerializer<Res>,
    ): Res {
        val text = signedIn(
            credentials,
            Request.Builder().url("${credentials.server}$path").patch(json(ZkJson.encodeToString(reqSerializer, body))),
        )
        return ZkJson.decodeFromString(resSerializer, text)
    }

    private suspend fun <Res> patchJsonSignedIn(
        credentials: Credentials,
        path: String,
        body: JsonObject,
        resSerializer: KSerializer<Res>,
    ): Res {
        val text = signedIn(
            credentials,
            Request.Builder().url("${credentials.server}$path").patch(json(ZkJson.encodeToString(JsonObject.serializer(), body))),
        )
        return ZkJson.decodeFromString(resSerializer, text)
    }

    private suspend fun uploadRaw(
        credentials: Credentials,
        path: String,
        contentType: String,
        bytes: ByteArray,
        idempotencyKey: String? = null,
    ): UploadedFile = ZkJson.decodeFromString(UploadedFile.serializer(), uploadRawText(credentials, path, contentType, bytes, idempotencyKey))

    private suspend fun uploadRawText(
        credentials: Credentials,
        path: String,
        contentType: String,
        bytes: ByteArray,
        idempotencyKey: String? = null,
    ): String {
        val mediaType = contentType.ifBlank { OCTET_STREAM }.toMediaTypeOrNull() ?: OCTET_STREAM.toMediaType()
        val request = Request.Builder().url("${credentials.server}$path").post(bytes.toRequestBody(mediaType))
        idempotencyKey?.let { request.header(IDEMPOTENCY_KEY, it) }
        return signedIn(credentials, request)
    }

    private fun pathPart(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun queryPart(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private suspend fun session(server: String, request: Request): DeviceSession {
        val body = ZkJson.decodeFromString(SessionBody.serializer(), call(request, signedIn = null))
        return DeviceSession(Credentials(server, body.token), body.device, body.member)
    }

    private fun <T> post(url: String, body: T, serializer: KSerializer<T>): Request =
        Request.Builder().url(url).post(json(ZkJson.encodeToString(serializer, body))).build()

    private fun newKey() = UUID.randomUUID().toString()

    /** The one door for signed-in calls: it adds the token, and the workspace the credentials name. */
    private suspend fun signedIn(credentials: Credentials, builder: Request.Builder): String {
        val request = builder.header("Authorization", "Bearer ${credentials.token}").build()
        val workspace = credentials.workspace ?: return call(request, credentials)
        val url = request.url.newBuilder().addQueryParameter(WORKSPACE_PARAM, workspace).build()
        return call(request.newBuilder().url(url).build(), credentials)
    }

    private suspend fun call(request: Request, signedIn: Credentials?): String {
        val answer = try {
            http.newCall(request.newBuilder().header("Accept", "application/json").build()).await()
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        if (answer.isSuccessful) return answer.text
        val error = runCatching { ZkJson.decodeFromString(ErrorBody.serializer(), answer.text).error }.getOrNull()
        if (signedIn != null && answer.code == 401) onUnauthorized(signedIn)
        if (isGatewayAnswer(answer.code, error)) {
            throw UnreachableException(if (request.method == "GET") SERVER_UNREACHABLE else OFFLINE_WRITE_REASON, cause = null)
        }
        throw ApiException(answer.code, error?.code.orEmpty(), error?.message?.ifBlank { null } ?: "The server answered ${answer.code}.")
    }

    private fun json(text: String): RequestBody = text.toRequestBody(JSON)

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val OCTET_STREAM = "application/octet-stream"
        const val WORKSPACE_PARAM = "workspace"
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
        const val WORKSPACES = "/api/workspaces"
        const val SIGNUP = "/api/signup"
    }
}

/** A status and body, read in full. */
private class Answer(val code: Int, val text: String) {
    val isSuccessful: Boolean get() = code in 200..299
}

/**
 * Runs the call on OkHttp's threads, cancelling it with the coroutine. The body is read there too:
 * it can arrive after the headers, and reading it on the caller's thread would block it (Main, on Android).
 */
private suspend fun Call.await(): Answer = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            val answer = try {
                response.use { Answer(it.code, it.body.string()) }
            } catch (e: IOException) {
                cont.resumeWithException(e)
                return
            }
            cont.resume(answer)
        }

        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
