package com.uesteibar.zirkular.session

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.DeviceSession
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.connect.thisDeviceName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

enum class SignOutReason {
    /** The server stopped taking this device's token: it was revoked, or the server was reset. */
    Expired,
}

private const val DRAFT_FILES_TIMEOUT_MS = 10_000L

sealed interface SessionState {
    data object Loading : SessionState
    data class SignedOut(val reason: SignOutReason? = null) : SessionState
    data class SignedIn(val session: StoredSession) : SessionState
}

/**
 * Whether this phone is connected, and to whom. Pairing or signing in stores the session;
 * signing out or any 401 on a signed-in call wipes it and goes back to Connect.
 */
class SessionRepository(
    private val store: SessionStore,
    http: OkHttpClient,
    private val scope: CoroutineScope,
    private val deviceName: () -> String = ::thisDeviceName,
    private val draftFiles: () -> Map<String, Set<String>> = { emptyMap() },
) {
    val api = ZirkularApi(http, onUnauthorized = ::expire)

    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _paired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits each time this phone has just been connected (a pairing code, a password, a switch), never on a restart. */
    val paired: SharedFlow<Unit> = _paired.asSharedFlow()

    /** Serialises every change to the stored session, so a late 401 cannot undo a newer sign-in. */
    private val writes = Mutex()

    fun session(): StoredSession? = (state.value as? SessionState.SignedIn)?.session

    fun credentials(): Credentials? = session()?.credentials

    /** Reads the stored session, then refreshes the member in the background. */
    suspend fun start() {
        val stored = writes.withLock { store.load() }
        _state.value = stored?.let { SessionState.SignedIn(it) } ?: SessionState.SignedOut()
        if (stored != null) scope.launch { refresh() }
    }

    /**
     * Fetches `GET /api/me` again; a server that is away keeps what is already known. When the
     * open workspace is gone, the one used before it opens. False when the server did not answer.
     */
    suspend fun refresh(): Boolean {
        val credentials = credentials() ?: return false
        val me = runCatching { api.me(credentials) }.getOrNull() ?: return false
        change(credentials) { it.copy(member = me.member).inWorkspaces(me.workspaces) }
        return true
    }

    /**
     * Opens one of the member's workspaces. One the phone has not heard of yet (just created, or
     * just invited to) is asked for first. False when they are not in it.
     */
    suspend fun openWorkspace(slug: String): Boolean {
        if (find(slug) == null) refresh()
        val credentials = credentials() ?: return false
        val workspace = find(slug) ?: return false
        change(credentials) { it.opening(workspace) }
        return true
    }

    /** Remembers the workspace just deleted here, across restarts; null once it is back. */
    suspend fun keepDeleted(deleted: DeletedWorkspace?) {
        val credentials = credentials() ?: return
        change(credentials) { it.copy(deleted = deleted) }
    }

    private fun find(slug: String): Workspace? = session()?.workspaces?.find { it.slug == slug }

    /** Rewrites the session of the device [on] belongs to, unless the phone has moved to another since. */
    private suspend fun change(on: Credentials, to: (StoredSession) -> StoredSession) = writes.withLock {
        val current = session()?.takeIf { it.credentials.isSameDevice(on) } ?: return@withLock
        keep(to(current))
    }

    private suspend fun keep(session: StoredSession) {
        store.save(session)
        store.saveRecent(session)
        _state.value = SessionState.SignedIn(session)
    }

    /** Drops the reason the phone was signed out, once a new attempt to connect starts. */
    fun clearSignOutReason() = _state.update { if (it is SessionState.SignedOut) SessionState.SignedOut() else it }

    suspend fun pair(server: String, code: String) = adopt(redeem(server, code))

    /** Trades a pairing code for a device session without signing in with it. */
    suspend fun redeem(server: String, code: String): DeviceSession = api.pair(server, code, deviceName())

    /**
     * Signs in as [device] in place of the current session, then revokes the old token in the
     * background, so the phone is never left signed out while the old server answers.
     */
    suspend fun switchTo(device: DeviceSession) {
        val old = credentials()
        adopt(device)
        if (old != null && !old.isSameDevice(device.credentials)) revoke(old)
    }

    /** Revokes a token this phone will not use, if its server can be reached. */
    fun revoke(credentials: Credentials) {
        scope.launch { runCatching { api.signOut(credentials) } }
    }

    suspend fun login(server: String, email: String, password: String) =
        adopt(api.login(server, email, password, deviceName()))

    /** Creates an account, connects this phone to it, and opens the workspace the server names. */
    suspend fun signUp(server: String, name: String, email: String, password: String) {
        val first = api.signUp(server, name, email, password)
        login(server, email, password)
        openWorkspace(first)
    }

    /**
     * Forgets this device here at once, then revokes its token on the server if it can be
     * reached: a slow or absent server never keeps the phone signed in. The files only drafts
     * hold are deleted before that, best effort.
     */
    suspend fun signOut() {
        val session = session()
        // Read first: forgetting the session clears the drafts, and the replica that says what else has them.
        val files = runCatching(draftFiles).getOrDefault(emptyMap())
        forget(reason = null, onlyIf = null)
        session ?: return
        withTimeoutOrNull(DRAFT_FILES_TIMEOUT_MS) {
            for (workspace in session.workspaces) {
                val there = session.credentials.copy(workspace = workspace.slug)
                files[workspace.id].orEmpty().forEach { runCatching { api.removeFile(there, it) } }
            }
        }
        runCatching { api.signOut(session.credentials) }
    }

    /** Called by any signed-in transport (REST or SSE) when the server answers 401. */
    fun onUnauthorized(failed: Credentials) = expire(failed)

    /** Opens the workspace this account used last on this phone, or its first. */
    private suspend fun adopt(device: DeviceSession) {
        val (server, token) = device.credentials
        val workspaces = runCatching { api.me(device.credentials).workspaces }.getOrDefault(emptyList())
        writes.withLock {
            val recent = store.loadRecent(server, device.member.id)
            keep(StoredSession(server, token, device.member, recent = recent).inWorkspaces(workspaces))
            _paired.tryEmit(Unit)
        }
    }

    private fun expire(failed: Credentials) {
        scope.launch { forget(SignOutReason.Expired, onlyIf = failed) }
    }

    private suspend fun forget(reason: SignOutReason?, onlyIf: Credentials?) = writes.withLock {
        if (onlyIf != null && credentials()?.isSameDevice(onlyIf) != true) return@withLock
        store.clear()
        _state.value = SessionState.SignedOut(reason)
    }
}
