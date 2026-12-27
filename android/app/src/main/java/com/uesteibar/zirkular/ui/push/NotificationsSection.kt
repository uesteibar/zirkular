package com.uesteibar.zirkular.ui.push

import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.R
import com.uesteibar.zirkular.ui.members.PillActionButton
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.NotificationSettings
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.push.ApiNotificationSettings
import com.uesteibar.zirkular.push.NotificationSettingsModel
import com.uesteibar.zirkular.push.NotificationsUi
import com.uesteibar.zirkular.push.PushSection
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkSwitchRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.ZoneId
import kotlinx.coroutines.launch

internal const val PUSH_UNAVAILABLE = "Push is not available in this build"
internal const val PUSH_NEEDS_PLAY = "Push needs Google Play services"
private const val NOTE_LINES = 4

internal const val PUSH_DENIED = "Notifications are turned off for Zirkular in the system settings. Allow them there to get pushes on this phone."
internal const val OPEN_SYSTEM_SETTINGS = "Open notification settings"
internal const val PHONE_SWITCH = "Notifications on this phone"
private const val QUIET_NOTE = "Pushes in quiet hours wait until they end, except due times"
private const val ALL_DEVICES_NOTE = "Same on all your devices"
private const val CLOCK_24H = true

/** Your own member screen: the push switch for this phone, then what you get pushed about and when. */
@Composable
fun NotificationsSection(
    api: ZirkularApi,
    credentials: Credentials,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val model = remember(credentials) { NotificationSettingsModel(ApiNotificationSettings(api, credentials)) { ZoneId.systemDefault().id } }
    val ui by model.state.collectAsStateWithLifecycle()
    val phone = rememberPushPhone(onProblem = onToast)
    LaunchedEffect(model) { model.load() }
    LaunchedEffect(ui.problem, ui.settings != null) {
        // A load that failed has its own retry line; a save that failed is said once.
        if (ui.problem != null && ui.settings != null) onToast(ui.problem!!)
    }
    NotificationsContent(
        section = phone.section,
        phoneBusy = phone.busy,
        ui = ui,
        zone = ZoneId.systemDefault().id,
        onPhone = phone.turn,
        onOpenSystemSettings = phone.openSystemSettings,
        onRetry = { scope.launch { model.load() } },
        onChange = { change -> scope.launch { change(model) } },
        modifier = modifier,
    )
}

/** One edit of the settings, applied to the model. */
typealias SettingsChange = suspend (NotificationSettingsModel) -> Unit

@Composable
fun NotificationsContent(
    section: PushSection,
    phoneBusy: Boolean,
    ui: NotificationsUi,
    zone: String,
    onPhone: (Boolean) -> Unit,
    onOpenSystemSettings: () -> Unit,
    onRetry: () -> Unit,
    onChange: (SettingsChange) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        ZkSectionHeader("Notifications")
        when (section) {
            PushSection.Unavailable -> Note(PUSH_UNAVAILABLE)
            PushSection.NoPlayServices -> Note(PUSH_NEEDS_PLAY)
            PushSection.Denied -> {
                Note(PUSH_DENIED)
                Box(Modifier.padding(horizontal = ZkDimens.page, vertical = 4.dp)) {
                    PillActionButton(label = OPEN_SYSTEM_SETTINGS, onClick = onOpenSystemSettings)
                }
            }
            PushSection.Off, PushSection.On -> ZkSwitchRow(
                title = PHONE_SWITCH,
                checked = section == PushSection.On,
                onCheckedChange = onPhone,
                enabled = !phoneBusy,
            )
        }
        val settings = ui.settings
        when {
            settings != null -> Settings(settings, ui.saving, zone, onChange)
            ui.problem != null -> ZkRow(
                title = ui.problem,
                trailing = { ZkButton("Retry", onClick = onRetry, kind = ZkButtonKind.Text) },
            )
            else -> Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) { ZkSpinner() }
        }
    }
}

@Composable
private fun Settings(settings: NotificationSettings, saving: Boolean, zone: String, onChange: (SettingsChange) -> Unit) {
    val free = !saving
    ZkSwitchRow("Requests to me", settings.requests, { v -> onChange { it.change(requests = v) } }, enabled = free)
    ZkSwitchRow("Mentions", settings.mentions, { v -> onChange { it.change(mentions = v) } }, enabled = free)
    ZkSwitchRow("Replies", settings.replies, { v -> onChange { it.change(replies = v) } }, enabled = free)
    ZkSwitchRow("Due times", settings.due, { v -> onChange { it.change(due = v) } }, enabled = free)
    val quiet = settings.quiet
    ZkSwitchRow(
        title = "Quiet hours",
        subtitle = QUIET_NOTE,
        checked = quiet.enabled,
        onCheckedChange = { v -> onChange { it.change(quietEnabled = v) } },
        enabled = free,
    )
    if (quiet.enabled) {
        TimeRow("From", quiet.from, free) { onChange { m -> m.change(quietFrom = it) } }
        TimeRow("To", quiet.to, free) { onChange { m -> m.change(quietTo = it) } }
        ZkSwitchRow("Whole weekend", quiet.weekend, { v -> onChange { it.change(quietWeekend = v) } }, enabled = free)
        Note("Times in $zone")
    }
    Spacer(Modifier.height(2.dp))
    Note(ALL_DEVICES_NOTE)
}

@Composable
private fun TimeRow(label: String, value: String, enabled: Boolean, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val (hour, minute) = remember(value) { parseClock(value) }
    ZkRow(
        title = label,
        trailing = { ZkText(value, color = Zk.colors.t2) },
        onClick = if (enabled) {
            { TimePickerDialog(context, R.style.Theme_Zirkular_Picker, { _, h, m -> onPick(formatClock(h, m)) }, hour, minute, CLOCK_24H).show() }
        } else {
            null
        },
    )
}

@Composable
internal fun Note(text: String) {
    ZkText(
        text = text,
        modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp),
        style = Zk.type.secondary,
        color = Zk.colors.t3,
        maxLines = NOTE_LINES,
    )
}

/** "HH:MM" as the server writes it → hour and minute. */
internal fun parseClock(value: String): Pair<Int, Int> {
    val parts = value.split(":")
    return (parts.getOrNull(0)?.toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
}

internal fun formatClock(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)
