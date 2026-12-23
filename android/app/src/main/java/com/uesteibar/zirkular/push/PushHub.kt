package com.uesteibar.zirkular.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaCache
import com.uesteibar.zirkular.session.AesGcmBox
import com.uesteibar.zirkular.session.KeystoreKey
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SessionState
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** Push on this phone: its config, keys, registration and notifications, made by hand like the app's other objects. */
class PushHub(
    private val context: Context,
    private val sessions: SessionRepository,
    http: OkHttpClient,
    /** The replica in memory: empty when a push is what started the app. */
    private val openReplica: () -> Replica,
    private val keptReplicas: ReplicaCache,
    val config: PushConfig = PushConfig.fromBuild(),
) {
    val store: PushStore by lazy {
        val data = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            context.preferencesDataStoreFile(PUSH_FILE)
        }
        PushStore(data, AesGcmBox { KeystoreKey.getOrCreate(KEY_ALIAS) })
    }

    val notifier: PushNotifier by lazy { PushNotifier(context) }

    val registrar: PushRegistrar by lazy {
        PushRegistrar(
            api = sessions.api,
            store = store,
            tokens = FcmTokenSource(context),
            relay = HttpPushRelay(http, config.relayBase),
            credentials = { sessions.credentials() },
        )
    }

    val handler: PushHandler by lazy {
        PushHandler(
            store,
            notifier,
            otherWorkspace = { slug ->
                val session = session()
                NotificationRules.otherWorkspace(slug, session?.workspace, session?.workspaces.orEmpty())
            },
            author = { slug, actorId -> authorOf(session(), slug, actorId, openReplica(), keptReplicas) },
        )
    }

    /** A push can be what starts the app, before the stored session is read. */
    private suspend fun session() = (sessions.state.first { it !is SessionState.Loading } as? SessionState.SignedIn)?.session

    /** Starts Firebase from this build's own values. Nothing is read from a file the app ships with. */
    fun initFirebase() {
        if (!config.available || FirebaseApp.getApps(context).isNotEmpty()) return
        FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setProjectId(config.projectId)
                .setApplicationId(config.applicationId)
                .setApiKey(config.apiKey)
                .setGcmSenderId(config.senderId)
                .build(),
        )
    }

    private companion object {
        const val PUSH_FILE = "push"
        const val KEY_ALIAS = "zirkular.push"
    }
}
