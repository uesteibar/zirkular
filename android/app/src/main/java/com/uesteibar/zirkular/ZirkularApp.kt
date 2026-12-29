package com.uesteibar.zirkular

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraXConfig
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.uesteibar.zirkular.pulse.PulseKnown
import com.uesteibar.zirkular.pulse.PulsePicksStore
import com.uesteibar.zirkular.pulse.PulseStore
import com.uesteibar.zirkular.pulse.pulseFiles
import com.uesteibar.zirkular.push.PushHub
import com.uesteibar.zirkular.releases.AppUpdates
import com.uesteibar.zirkular.releases.readChangelog
import com.uesteibar.zirkular.releases.UpdateDebug
import com.uesteibar.zirkular.releases.UpdateSource
import com.uesteibar.zirkular.releases.WhatsNew
import com.uesteibar.zirkular.replica.ApiReplicaBackend
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.FileReplicaCache
import com.uesteibar.zirkular.replica.OkHttpSyncStream
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.replicaKey
import com.uesteibar.zirkular.ui.push.PushCardTurn
import com.uesteibar.zirkular.ui.setup.KeptSteps
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.session.getStartedKey
import com.uesteibar.zirkular.session.GetStartedStore
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.session.AesGcmBox
import com.uesteibar.zirkular.session.KeystoreKey
import com.uesteibar.zirkular.session.LatestViewStore
import com.uesteibar.zirkular.session.latestViewKey
import com.uesteibar.zirkular.session.LayoutStore
import com.uesteibar.zirkular.session.ScopeStore
import com.uesteibar.zirkular.ui.inbox.ScopePage
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.session.SessionStore
import com.uesteibar.zirkular.session.WaitingStore
import com.uesteibar.zirkular.session.WorkspaceWrites
import com.uesteibar.zirkular.session.layoutPrefKey
import com.uesteibar.zirkular.session.sanitizeLayoutForPage
import com.uesteibar.zirkular.shortcuts.ShortcutPublisher
import com.uesteibar.zirkular.text.JsonDraftFile
import com.uesteibar.zirkular.text.ReplicaDraftServer
import com.uesteibar.zirkular.text.TextDrafts
import com.uesteibar.zirkular.ui.drafts.DraftStore
import com.uesteibar.zirkular.ui.drafts.onlyDraftFiles
import com.uesteibar.zirkular.ui.drafts.PrefsDraftDisk
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import com.uesteibar.zirkular.ui.shell.LatestView
import com.uesteibar.zirkular.ui.shell.LinkDesk
import com.uesteibar.zirkular.widget.TodayWidgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** The app's few long-lived objects, made by hand: there is no DI framework. */
class ZirkularApp : Application(), CameraXConfig.Provider {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val mainScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val sessions: SessionRepository by lazy {
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            preferencesDataStoreFile(SESSION_FILE)
        }
        SessionRepository(
            SessionStore(data, AesGcmBox { KeystoreKey.getOrCreate(KEY_ALIAS) }),
            http,
            scope,
            draftFiles = { draftStore.onlyDraftFiles(replica.state.value.view.files) },
        )
    }

    private val replicaCache by lazy { FileReplicaCache(File(noBackupFilesDir, REPLICA_DIR)) }

    val push: PushHub by lazy { PushHub(this, sessions, http, openReplica = { replica.state.value.view }, keptReplicas = replicaCache) }

    /** Whose turn the "get notified" card is. */
    val pushCard: PushCardTurn by lazy { PushCardTurn(push.config.available, push.store::cardShown, push.store::markCardShown, scope) }

    val replica: ReplicaStore by lazy {
        ReplicaStore(
            backend = ApiReplicaBackend(sessions.api),
            stream = OkHttpSyncStream(http, onUnauthorized = sessions::onUnauthorized),
            cache = replicaCache,
            scope = scope,
            initialForeground = false,
            onLog = { Log.i("ZkSync", it) },
            onAccountChanged = { accountChanges.trySend(Unit) },
        )
    }

    /** The stream said the member's workspaces may be others now. Conflated: one question answers a burst. */
    private val accountChanges = Channel<Unit>(Channel.CONFLATED)

    val writes: ReplicaWrites by lazy { ReplicaWrites(replica, sessions.api, waiting) }

    val workspaceWrites: WorkspaceWrites by lazy { WorkspaceWrites(sessions) }

    /** The titles and descriptions being typed: kept on the phone until the server has them. */
    val drafts: TextDrafts by lazy {
        TextDrafts(
            file = JsonDraftFile(File(noBackupFilesDir, DRAFTS_FILE), scope),
            server = ReplicaDraftServer(sessions.api, replica, writes) { replica.activeSession()?.member?.id.orEmpty() },
            session = replica::activeSession,
            scope = mainScope,
            notify = { notices.tryEmit(it) },
        )
    }

    /** The unsent comments and New issues: kept on the phone until they are sent or the account signs out. */
    val draftStore: DraftStore by lazy {
        DraftStore(PrefsDraftDisk(getSharedPreferences(DRAFT_BOXES_PREFS, MODE_PRIVATE)))
    }

    /** How much waits in each workspace: the switcher and the dot on the pill read it. */
    val waiting: WaitingStore by lazy { WaitingStore(sessions.api::workspacesWaiting, scope) }

    private val viewPrefs by lazy {
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            preferencesDataStoreFile(LAYOUT_PREFS_FILE)
        }
    }

    val layoutStore: LayoutStore by lazy { LayoutStore(viewPrefs) }

    private val scopeStore: ScopeStore by lazy { ScopeStore(viewPrefs) }

    val savedScopes = MutableStateFlow<Map<ScopePage, Set<String>>>(emptyMap())

    fun persistScope(page: ScopePage, ids: Set<String>) {
        savedScopes.value = savedScopes.value + (page to ids)
        scope.launch { scopeStore.save(page, ids) }
    }

    val savedLayouts = MutableStateFlow<Map<String, ProjectLayout>>(emptyMap())

    fun persistLayout(pageScope: String, layout: ProjectLayout) {
        val clean = sanitizeLayoutForPage(layout, pageScope)
        savedLayouts.value = savedLayouts.value + (layoutPrefKey(pageScope) to clean)
        scope.launch { layoutStore.save(pageScope, clean) }
    }

    val savedShowSubIssues = MutableStateFlow(true)

    fun persistShowSubIssues(show: Boolean) {
        savedShowSubIssues.value = show
        scope.launch { layoutStore.saveShowSubIssues(show) }
    }

    private val latestViewStore: LatestViewStore by lazy { LatestViewStore(viewPrefs) }

    /** Held in memory, so that the shell of a workspace has its view as it starts. */
    val savedViews = MutableStateFlow<Map<String, LatestView>>(emptyMap())

    fun persistView(key: ReplicaKey, view: LatestView) {
        if (savedViews.value[latestViewKey(key)] == view) return
        savedViews.value += latestViewKey(key) to view
        scope.launch { latestViewStore.save(key, view) }
    }

    private val getStartedStore: GetStartedStore by lazy { GetStartedStore(viewPrefs) }

    val savedGetStarted = MutableStateFlow<Map<String, GetStartedMark>?>(null)

    fun persistGetStarted(key: ReplicaKey, mark: GetStartedMark) {
        savedGetStarted.value = savedGetStarted.value.orEmpty() + (getStartedKey(key) to mark)
        scope.launch { getStartedStore.save(key, mark) }
    }

    /** What the phone keeps of the first steps. */
    val keptSteps: KeptSteps by lazy { KeptSteps(viewPrefs, scope) }

    /** What the last update of the app brought. */
    val whatsNew: WhatsNew by lazy { WhatsNew(viewPrefs, scope) }

    /** The newer version of the app, if there is one. */
    val updates: AppUpdates by lazy {
        val source = UpdateDebug.source(this) ?: UpdateSource.ofBuild(BuildConfig.VERSION_NAME, BuildConfig.DEBUG)
        AppUpdates(source, viewPrefs, http, File(cacheDir, UPDATES_DIR), scope)
    }

    /** The Pulse page's data. */
    val pulse: PulseStore by lazy {
        PulseStore(
            fetch = sessions.api::pulse,
            data = { replica.state.value.view.let { PulseKnown(it.projects.keys, it.members.keys) } },
            saved = pulseFiles(File(noBackupFilesDir, PULSE_DIR)),
            keptPicks = PulsePicksStore(viewPrefs),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            elapsed = SystemClock::elapsedRealtime,
        )
    }

    /** The text of a `zirkular://pair` link that opened the app, until Connect takes it. */
    val pendingLink = MutableStateFlow<String?>(null)

    /** The links to a page of the app: from a notification, a widget, the app icon or another app. */
    val links: LinkDesk by lazy { LinkDesk(sessions.state, sessions::openWorkspace, scope) }

    /** Messages from writes made outside any screen (a widget's check), shown as a toast while the app is in front. */
    val notices = MutableSharedFlow<String>(extraBufferCapacity = NOTICE_BUFFER)

    val todayWidgets: TodayWidgets by lazy { TodayWidgets(this) }

    override fun onCreate() {
        super.onCreate()
        registerForegroundObserver()
        scope.launch { savedLayouts.value = layoutStore.loadAll() }
        scope.launch { savedScopes.value = scopeStore.loadAll() }
        scope.launch { savedShowSubIssues.value = layoutStore.loadShowSubIssues() }
        scope.launch { savedGetStarted.value = getStartedStore.loadAll() }
        scope.launch { keptSteps.load() }
        scope.launch { savedViews.value = latestViewStore.loadAll() + savedViews.value }
        scope.launch { whatsNew.start(readChangelog(assets.open(CHANGELOG_ASSET).bufferedReader().use { it.readText() })) }
        scope.launch { updates.start() }
        push.initFirebase()
        scope.launch { sessions.start() }
        scope.launch { for (change in accountChanges) sessions.refresh() }
        val signedIn = sessions.state.filter { it != SessionState.Loading }.map { (it as? SessionState.SignedIn)?.session }
        scope.launch { ShortcutPublisher(this@ZirkularApp).follow(signedIn) }
        waiting.follow(
            sessions = signedIn,
            live = replica.state.map { it.connection == ConnectionState.Live },
            events = replica.allEvents,
        )
        pulse.follow(replica.state.map { it.connection }, replica.logEvents)
        mainScope.launch { drafts.follow(replica.state.map { if (it.caughtUp) it.key else null }) }
        scope.launch {
            sessions.state.collect { state ->
                when (state) {
                    SessionState.Loading -> Unit
                    is SessionState.SignedIn -> {
                        draftStore.keepOnly(state.session.replicaKey)
                        replica.start(state.session)
                        pulse.keepOnly(state.session)
                        if (push.config.available) runCatching { push.registrar.ensureRegistered() }
                    }
                    is SessionState.SignedOut -> {
                        withContext(Dispatchers.Main) { drafts.clear() }
                        draftStore.clear()
                        savedViews.value = emptyMap()
                        latestViewStore.clear()
                        keptSteps.forgetCodes()
                        replica.wipe()
                        pulse.forget()
                        // Sign-out and a 401 both land here: the keys and the notifications go.
                        runCatching { push.registrar.wipe() }
                        push.notifier.clearAll()
                    }
                }
            }
        }
        scope.launch { todayWidgets.followReplica() }
        scope.launch {
            sessions.paired.collect {
                // Nothing before a sign-in is news to the person who signs in.
                whatsNew.markAllSeen()
                pushCard.paired()
            }
        }
    }

    private fun registerForegroundObserver() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            private var changingConfig = false

            override fun onActivityStarted(activity: Activity) {
                val enteredForeground = started == 0 && !changingConfig
                changingConfig = false
                started++
                if (!enteredForeground) return
                replica.setForeground(true)
                scope.launch { updates.askIfDue() }
            }

            override fun onActivityStopped(activity: Activity) {
                changingConfig = activity.isChangingConfigurations
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !changingConfig) replica.setForeground(false)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Only the back camera reads codes, so CameraX need not look for others when it starts. */
    override fun getCameraXConfig(): CameraXConfig =
        CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
            .setAvailableCamerasLimiter(CameraSelector.DEFAULT_BACK_CAMERA)
            .setMinimumLoggingLevel(Log.ERROR)
            .build()

    private companion object {
        const val SESSION_FILE = "session"
        const val LAYOUT_PREFS_FILE = "layout_prefs"
        const val KEY_ALIAS = "zirkular.session"
        const val REPLICA_DIR = "replica"
        const val PULSE_DIR = "pulse"
        /** In the cache folder; res/xml/update_paths.xml names it too. */
        const val UPDATES_DIR = "updates"
        /** android/changelog.json (build.gradle.kts). */
        const val CHANGELOG_ASSET = "changelog.json"
        const val DRAFTS_FILE = "drafts.json"
        const val DRAFT_BOXES_PREFS = "draft_boxes"
        const val NOTICE_BUFFER = 4
    }
}
