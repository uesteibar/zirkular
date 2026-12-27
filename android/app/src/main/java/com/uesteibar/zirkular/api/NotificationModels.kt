package com.uesteibar.zirkular.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Body of `PUT /api/devices/current/push`: where to send, and the keys that seal it. */
@Serializable
data class PushSubscription(val endpoint: String, val p256dh: String, val auth: String) {
    override fun toString() = "PushSubscription(endpoint=…, keys=…)"
}

/** Quiet hours: pushes in this window wait until it ends, reminders excepted. Times are `HH:MM`, 24 hours, in [tz]. */
@Serializable
data class QuietHours(
    val enabled: Boolean = false,
    val from: String = "22:00",
    val to: String = "08:00",
    val weekend: Boolean = false,
    val tz: String = "",
)

/**
 * What a person is notified about (`GET /api/me/notifications`): the same on all their devices. [due] is the reminders
 * at an issue's due time; a server from before them says nothing of it, which reads as on.
 */
@Serializable
data class NotificationSettings(
    val requests: Boolean = true,
    val mentions: Boolean = true,
    val replies: Boolean = true,
    val due: Boolean = true,
    val quiet: QuietHours = QuietHours(),
)

/**
 * `PATCH /api/me/notifications`. Only what is set is sent. [tz] rides with every save, in `quiet`,
 * so the server always knows which clock "22:00" is on.
 */
data class NotificationSettingsPatch(
    val tz: String,
    val requests: Boolean? = null,
    val mentions: Boolean? = null,
    val replies: Boolean? = null,
    val due: Boolean? = null,
    val quietEnabled: Boolean? = null,
    val quietFrom: String? = null,
    val quietTo: String? = null,
    val quietWeekend: Boolean? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        requests?.let { put("requests", JsonPrimitive(it)) }
        mentions?.let { put("mentions", JsonPrimitive(it)) }
        replies?.let { put("replies", JsonPrimitive(it)) }
        due?.let { put("due", JsonPrimitive(it)) }
        put("quiet", buildJsonObject {
            quietEnabled?.let { put("enabled", JsonPrimitive(it)) }
            quietFrom?.let { put("from", JsonPrimitive(it)) }
            quietTo?.let { put("to", JsonPrimitive(it)) }
            quietWeekend?.let { put("weekend", JsonPrimitive(it)) }
            put("tz", JsonPrimitive(tz))
        })
    }
}
