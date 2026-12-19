package com.uesteibar.zirkular

import android.app.Application
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraXConfig
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.uesteibar.zirkular.session.AesGcmBox
import com.uesteibar.zirkular.session.KeystoreKey
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** The app's few long-lived objects, made by hand: there is no DI framework. */
class ZirkularApp : Application(), CameraXConfig.Provider {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
        SessionRepository(SessionStore(data, AesGcmBox { KeystoreKey.getOrCreate(KEY_ALIAS) }), http, scope)
    }

    /** The text of a `zirkular://pair` link that opened the app, until Connect takes it. */
    val pendingLink = MutableStateFlow<String?>(null)

    override fun onCreate() {
        super.onCreate()
        scope.launch { sessions.start() }
    }

    /** Only the back camera reads codes, so CameraX need not look for others when it starts. */
    override fun getCameraXConfig(): CameraXConfig =
        CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
            .setAvailableCamerasLimiter(CameraSelector.DEFAULT_BACK_CAMERA)
            .setMinimumLoggingLevel(Log.ERROR)
            .build()

    private companion object {
        const val SESSION_FILE = "session"
        const val KEY_ALIAS = "zirkular.session"
    }
}
