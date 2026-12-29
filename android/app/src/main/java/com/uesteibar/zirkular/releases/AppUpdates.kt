package com.uesteibar.zirkular.releases

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

enum class UpdateProblem { Unreachable, Wrong }

/** How far the APK of the newer version is. */
sealed interface Download {
    data object Idle : Download

    /** [share] of it has come, from 0 to 1. */
    data class Running(val share: Float) : Download

    /** It is on the phone, and is the published file. */
    data class Ready(val apk: File) : Download
    data class Failed(val problem: UpdateProblem) : Download
}

/**
 * Tells of a newer version of the app and downloads it. It asks at most once a day, while the app is in front, and
 * says nothing when that fails. Without a [source] it never asks.
 */
class AppUpdates(
    private val source: UpdateSource?,
    private val data: DataStore<Preferences>,
    http: OkHttpClient,
    folder: File,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    // A redirect stays on https.
    private val http = http.newBuilder().followSslRedirects(false).build()
    private val file = ApkDownload(this.http, folder)
    private val userAgent = "Zirkular-Android/${source?.running}"

    /** Whether this build can learn of a newer version at all. */
    val available: Boolean = source != null

    /** The setting "Check for updates". */
    val checks: StateFlow<Boolean> = data.data.map(::checksIn).stateIn(scope, SharingStarted.Eagerly, true)

    /** The newer version to tell of; null for none, and until read from the phone. */
    val offer: StateFlow<UpdateFile?> = data.data.map(::offerIn).stateIn(scope, SharingStarted.Eagerly, null)

    private val _download = MutableStateFlow<Download>(Download.Idle)
    val download: StateFlow<Download> = _download.asStateFlow()
    private var downloading: Job? = null

    private fun checksIn(prefs: Preferences) = prefs[CHECKS] != false

    private fun offerIn(prefs: Preferences): UpdateFile? {
        val file = prefs[FILE]?.takeIf { checksIn(prefs) }?.let { source?.read(it) } ?: return null
        return file.takeIf { isNewer(it.version, than = source!!.running) && it.version != prefs[HIDDEN] }
    }

    /** Removes the APK that brought the running version, or that nobody is told of any more. */
    suspend fun start() {
        if (offerIn(data.data.first()) == null) withContext(Dispatchers.IO) { file.clear() }
    }

    /** Asks for the newest version, unless it did in the last 24 hours. A failure counts too, and keeps what is known. */
    suspend fun askIfDue() {
        val source = source ?: return
        var due = false
        data.edit { prefs ->
            val at = now()
            // A clock that went back makes a time in the future: that one says nothing.
            due = checksIn(prefs) && prefs[ASKED_AT]?.let { at - it in 0 until ASK_AGAIN_MS } != true
            if (due) prefs[ASKED_AT] = at
        }
        if (!due) return
        val text = newest(source.address)?.takeIf { source.read(it) != null } ?: return
        data.edit { it[FILE] = text }
    }

    private suspend fun newest(address: String): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(address).header("User-Agent", userAgent).build()
        try {
            http.newBuilder().callTimeout(ASK_SECONDS, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                val body = response.body.source()
                val fits = response.isSuccessful && !body.request(UpdateSource.MAX_FILE_BYTES + 1)
                if (fits) body.readUtf8() else null
            }
        } catch (_: IOException) {
            null
        }
    }

    fun setChecks(on: Boolean): Job = scope.launch {
        data.edit { it[CHECKS] = on }
        if (on) askIfDue()
    }

    /** Says no more of [version]. The next one is told again. */
    fun hide(version: String): Job = scope.launch { data.edit { it[HIDDEN] = version } }

    /** Gets the APK of the version on offer. It goes on when the sheet closes. */
    fun get() {
        // By what is shown, not by the job: that one ends a moment after it said how it went.
        if (_download.value is Download.Running) return
        _download.value = Download.Running(0f)
        val before = downloading
        downloading = scope.launch {
            before?.join()
            val offered = offerIn(data.data.first())
            _download.value = if (offered == null) Download.Idle else fetch(offered)
        }.apply {
            // Also when it was stopped before it began.
            invokeOnCompletion { if (it is CancellationException) _download.value = Download.Idle }
        }
    }

    private suspend fun fetch(offered: UpdateFile): Download = try {
        Download.Ready(file.fetch(offered, userAgent) { _download.value = Download.Running(it) })
    } catch (e: IOException) {
        // Stopping it ends the read with an IOException too: that is no failure.
        currentCoroutineContext().ensureActive()
        Download.Failed(if (e is WrongFileException) UpdateProblem.Wrong else UpdateProblem.Unreachable)
    }

    fun cancel() {
        downloading?.cancel()
    }

    /** The next look at the sheet starts afresh. */
    fun forgetFailure() = _download.update { if (it is Download.Failed) Download.Idle else it }

    private companion object {
        const val ASK_AGAIN_MS = 24 * 60 * 60 * 1000L
        const val ASK_SECONDS = 30L
        val CHECKS = booleanPreferencesKey("update_checks")
        val ASKED_AT = longPreferencesKey("update_asked_at")
        val FILE = stringPreferencesKey("update_file")
        val HIDDEN = stringPreferencesKey("update_hidden")
    }
}
