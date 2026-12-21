package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.BuildConfig

/**
 * What this build knows about push, from its [BuildConfig]. The public repository holds none of it:
 * Gradle fills the values from the developer's own Firebase file or environment. A build without
 * them has push off, and says so.
 */
data class PushConfig(
    val projectId: String,
    val applicationId: String,
    val apiKey: String,
    val senderId: String,
    val relayUrl: String,
) {
    val available: Boolean
        get() = listOf(projectId, applicationId, apiKey, senderId, relayUrl).all { it.isNotBlank() }

    val relayBase: String get() = relayUrl.trim().trimEnd('/')

    companion object {
        fun fromBuild() = PushConfig(
            projectId = BuildConfig.ZK_FIREBASE_PROJECT_ID,
            applicationId = BuildConfig.ZK_FIREBASE_APPLICATION_ID,
            apiKey = BuildConfig.ZK_FIREBASE_API_KEY,
            senderId = BuildConfig.ZK_FIREBASE_SENDER_ID,
            relayUrl = BuildConfig.ZK_PUSH_RELAY_URL,
        )
    }
}

/** Which Notifications section the member screen shows. */
enum class PushSection {
    /** This build has no Firebase or relay: "Push is not available in this build". */
    Unavailable,

    /** "Push needs Google Play services", and no switch. */
    NoPlayServices,

    /** The system permission is refused or taken back: how to allow it, and a button to settings. */
    Denied,
    Off,
    On,
    ;

    companion object {
        fun of(
            config: PushConfig,
            playServices: Boolean,
            permissionGranted: Boolean,
            refused: Boolean,
            enabled: Boolean,
        ): PushSection = when {
            !config.available -> Unavailable
            !playServices -> NoPlayServices
            !permissionGranted && (refused || enabled) -> Denied
            enabled -> On
            else -> Off
        }
    }
}
