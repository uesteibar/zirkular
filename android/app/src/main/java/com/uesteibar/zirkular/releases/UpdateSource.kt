package com.uesteibar.zirkular.releases

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.Serializable

private const val RELEASES = "https://github.com/uesteibar/zirkular/releases"
private const val UPDATE_FILE = "$RELEASES/download/server-builds/android.json"

/** Developer builds have this version (build.gradle.kts). */
private const val NO_VERSION = "0.0.0"

/** `android.json`: the newest release of the app. deploy/publish.sh writes it. */
@Serializable
data class UpdateFile(
    val version: String,
    val url: String,
    val sha256: String,
    val size: Long,
    /** What the releases after the running one bring, newest first. */
    val releases: List<Release> = emptyList(),
) {
    val page: String get() = "$RELEASES/tag/android-v$version"
}

/** The [address] of `android.json`, the [running] version that asks, and which addresses an APK [mayComeFrom]. */
class UpdateSource(val address: String, val running: String, private val mayComeFrom: (url: String) -> Boolean) {
    /** The newest release as [text] says it; null when it is not a whole and well-formed `android.json`. */
    fun read(text: String): UpdateFile? {
        val file = runCatching { ZkJson.decodeFromString(UpdateFile.serializer(), text) }.getOrNull() ?: return null
        val good = isVersion(file.version) && SHA256.matches(file.sha256) && file.size in 1..MAX_APK_BYTES && mayComeFrom(file.url)
        if (!good) return null
        return file.copy(releases = file.releases.filter { isNewer(it.version, than = running) })
    }

    companion object {
        /** `android.json` is refused over this size. */
        const val MAX_FILE_BYTES = 64 * 1024L
        private const val MAX_APK_BYTES = 200 * 1024 * 1024L
        private val SHA256 = Regex("[0-9a-f]{64}")

        /** An APK of a GitHub release of this repository. No other host, repository or path. */
        private val RELEASED_APK = Regex(Regex.escape("$RELEASES/download/") + """[A-Za-z0-9][\w.-]*/[A-Za-z0-9][\w.-]*\.apk""")

        /** Null for a developer build, which never asks. */
        fun ofBuild(version: String, debug: Boolean): UpdateSource? =
            if (debug || version == NO_VERSION) null else UpdateSource(UPDATE_FILE, version, RELEASED_APK::matches)
    }
}
