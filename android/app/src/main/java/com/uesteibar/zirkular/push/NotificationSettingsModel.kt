package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.NotificationSettings
import com.uesteibar.zirkular.api.NotificationSettingsPatch
import com.uesteibar.zirkular.api.ZirkularApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface NotificationSettingsBackend {
    suspend fun get(): NotificationSettings
    suspend fun patch(patch: NotificationSettingsPatch): NotificationSettings
}

class ApiNotificationSettings(private val api: ZirkularApi, private val credentials: Credentials) : NotificationSettingsBackend {
    override suspend fun get() = api.notificationSettings(credentials)
    override suspend fun patch(patch: NotificationSettingsPatch) = api.patchNotificationSettings(credentials, patch)
}

data class NotificationsUi(
    /** Null until the first load. */
    val settings: NotificationSettings? = null,
    val saving: Boolean = false,
    val problem: String? = null,
)

/**
 * The member screen's notification settings. A change shows at once, is saved with this phone's time zone, and
 * what the server answers is what stays; one the server refuses goes back, with its reason. One save at a time.
 */
class NotificationSettingsModel(
    private val backend: NotificationSettingsBackend,
    private val zone: () -> String,
) {
    private val _state = MutableStateFlow(NotificationsUi())
    val state: StateFlow<NotificationsUi> = _state.asStateFlow()

    suspend fun load() {
        try {
            val settings = backend.get()
            _state.update { it.copy(settings = settings, problem = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(problem = e.message ?: COULD_NOT_LOAD) }
        }
    }

    suspend fun change(
        requests: Boolean? = null,
        mentions: Boolean? = null,
        replies: Boolean? = null,
        due: Boolean? = null,
        quietEnabled: Boolean? = null,
        quietFrom: String? = null,
        quietTo: String? = null,
        quietWeekend: Boolean? = null,
    ) {
        val before = _state.value
        val current = before.settings ?: return
        if (before.saving) return
        val patch = NotificationSettingsPatch(zone(), requests, mentions, replies, due, quietEnabled, quietFrom, quietTo, quietWeekend)
        _state.value = NotificationsUi(
            settings = current.copy(
                requests = requests ?: current.requests,
                mentions = mentions ?: current.mentions,
                replies = replies ?: current.replies,
                due = due ?: current.due,
                quiet = current.quiet.copy(
                    enabled = quietEnabled ?: current.quiet.enabled,
                    from = quietFrom ?: current.quiet.from,
                    to = quietTo ?: current.quiet.to,
                    weekend = quietWeekend ?: current.quiet.weekend,
                ),
            ),
            saving = true,
        )
        try {
            val saved = backend.patch(patch)
            _state.value = NotificationsUi(settings = saved)
        } catch (e: CancellationException) {
            _state.value = NotificationsUi(settings = current)
            throw e
        } catch (e: Exception) {
            _state.value = NotificationsUi(settings = current, problem = e.message ?: COULD_NOT_SAVE)
        }
    }

    private companion object {
        const val COULD_NOT_LOAD = "Could not load your notification settings"
        const val COULD_NOT_SAVE = "Could not save that"
    }
}
