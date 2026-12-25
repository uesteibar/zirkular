package com.uesteibar.zirkular.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.replica.CardPlace
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.daily.DoneToggle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** How long a burst of replica changes settles before the widget redraws. */
private const val REDRAW_DEBOUNCE_MS = 500L

/** How long a widget tap waits for this phone's copy of the workspace to load from disk. */
private const val CACHE_LOAD_TIMEOUT_MS = 3_000L

/** A background refresh's catch-up from the server; a receiver has about ten seconds before the system gives up on it. */
private const val REFRESH_TIMEOUT_MS = 8_000L

/** A redraw by the clock may come this late, so the alarm needs no exact-alarm permission. */
private val CLOCK_REDRAW_WINDOW_MS = TimeUnit.MINUTES.toMillis(15)

/**
 * Redraws the Today widget, after catching up from the server when signed in. The one way in for
 * anything that learns the workspace changed while the app is not running (push, in ZIR-164).
 */
fun refreshTodayWidget(context: Context): Job = (context.applicationContext as ZirkularApp).todayWidgets.refresh()

/**
 * The Today widget in this process: the checks still in their window, the writes they send, and redraws.
 * A check lives only in memory; if the process dies inside the window, the write has already gone.
 */
class TodayWidgets(private val app: ZirkularApp, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var checks: Map<String, WidgetCheck> = emptyMap()
    private val lastWrites = mutableMapOf<String, Deferred<WriteResult<Unit>>>()

    fun refresh(): Job = app.scope.launch {
        if (awaitReplica() != null) app.replica.catchUp(timeoutMs = REFRESH_TIMEOUT_MS)
        redraw()
    }

    /** Redraws whenever the workspace or the session changes while the process lives. */
    @OptIn(FlowPreview::class)
    suspend fun followReplica() {
        combine(app.replica.state, app.sessions.state) { replica, session -> Triple(replica.ready, replica.view, session) }
            .distinctUntilChanged()
            .debounce(REDRAW_DEBOUNCE_MS)
            .collect { redraw() }
    }

    /**
     * A tap on a row's round check: marks the issue Done, or, inside the window, puts it back.
     * Returns once the row is redrawn; the write finishes on its own.
     */
    suspend fun onCheckTapped(key: String) {
        val session = awaitReplica() ?: return redraw()
        val view = app.replica.state.value.view
        val write = synchronized(lock) {
            val tap = tapCheck(view, session.member.id, key, checks, clock())
            val send = tap?.toggle as? DoneToggle.Send ?: return@synchronized null
            val place = checks[key]?.place?.takeIf { it.status == send.target } ?: CardPlace(send.target)
            checks = tap.checks
            val prior = lastWrites[key]
            // Undispatched, so the change is staged in the replica before the redraw below reads it.
            val write = app.scope.async(start = CoroutineStart.UNDISPATCHED) {
                val after: (suspend () -> WriteResult<*>)? = prior?.let { { it.await() } }
                // The only way the widget opens an issue again is by taking its own check back.
                if (isClosed(send.target)) app.writes.updateIssue(key, IssuePatch(status = send.target), after)
                else app.writes.undoStatus(key, place, after)
            }
            lastWrites[key] = write
            Triple(write, tap.checks[key], key in tap.checks)
        }
        redraw()
        if (write == null) return
        val (sent, check, checked) = write
        if (checked) {
            app.scope.launch {
                delay(CHECK_WINDOW_MS)
                redraw()
            }
        }
        app.scope.launch { settle(key, sent, check) }
    }

    private suspend fun settle(key: String, write: Deferred<WriteResult<Unit>>, check: WidgetCheck?) {
        val result = write.await()
        synchronized(lock) { if (lastWrites[key] === write) lastWrites.remove(key) }
        when (result) {
            is WriteResult.Ok -> {
                // The stream is paused in the background, so nothing else brings the event.
                result.events.maxOfOrNull { it.seq }?.let { app.replica.catchUp(minSeq = it, timeoutMs = REFRESH_TIMEOUT_MS) }
            }
            is WriteResult.Refused -> {
                synchronized(lock) { if (check != null && checks[key] == check) checks = checks - key }
                app.notices.tryEmit(result.message)
                redraw()
            }
        }
    }

    fun redraw() {
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, TodayWidgetProvider::class.java))
        if (ids.isEmpty()) return
        val screen = screen()
        manager.updateAppWidget(ids, todayWidgetViews(app, screen))
        scheduleClockRedraw(screen)
    }

    private fun screen(): TodayWidgetScreen {
        val session = when (val s = app.sessions.state.value) {
            SessionState.Loading -> return TodayWidgetScreen.Loading
            is SessionState.SignedOut -> return TodayWidgetScreen.SignedOut
            is SessionState.SignedIn -> s.session
        }
        val replica = app.replica.state.value
        if (!replica.ready) return TodayWidgetScreen.Loading
        val active = synchronized(lock) { checks }
        val now = now()
        val content = todayWidgetContent(replica.view, session.member.id, now, active)
        return TodayWidgetScreen.Ready(now, content, replica.view.projects)
    }

    /** The signed-in session once this phone's copy of the workspace is loaded, from disk or the server; null if signed out. */
    private suspend fun awaitReplica(): StoredSession? {
        val state = app.sessions.state.first { it !is SessionState.Loading }
        val session = (state as? SessionState.SignedIn)?.session ?: return null
        app.replica.start(session)
        val loaded = withTimeoutOrNull(CACHE_LOAD_TIMEOUT_MS) { app.replica.state.first { it.ready } } != null
        if (!loaded) app.replica.catchUp(timeoutMs = REFRESH_TIMEOUT_MS)
        return session.takeIf { app.replica.state.value.ready }
    }

    private fun now(): ZonedDateTime = Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault())

    /** A time passes and the day moves on, though nothing in the workspace changed. */
    private fun scheduleClockRedraw(screen: TodayWidgetScreen) {
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val content = (screen as? TodayWidgetScreen.Ready)?.content ?: TodayWidgetContent(emptyList())
        alarms.setWindow(AlarmManager.RTC, nextRedraw(content, now()).toEpochMilli(), CLOCK_REDRAW_WINDOW_MS, clockRedrawIntent(app))
    }

    fun cancelClockRedraw() {
        app.getSystemService(AlarmManager::class.java)?.cancel(clockRedrawIntent(app))
    }
}

private fun clockRedrawIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
    context,
    0,
    Intent(context, TodayWidgetProvider::class.java).setAction(ACTION_REDRAW),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)
