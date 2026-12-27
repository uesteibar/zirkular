package com.uesteibar.zirkular.ui.push

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import kotlinx.coroutines.launch

internal const val PUSH_CARD_TITLE = "Get notified when an agent needs you"
internal const val PUSH_CARD_MESSAGE = "A push tells you when a request, a mention or a reply is waiting, or an issue is due. You can change this any time on your profile."
internal const val PUSH_CARD_TURN_ON = "Turn on"
internal const val PUSH_CARD_NOT_NOW = "Not now"

/**
 * Shown once, after pairing, when this build can push. "Turn on" asks the system for the permission
 * (Android 13+) and registers; "Not now" leaves push off until it is turned on in the Notifications section.
 */
@Composable
fun PushCard(onToast: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as ZirkularApp
    val open by app.pushCardOpen.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val phone = rememberPushPhone(onProblem = onToast)

    fun close() {
        app.pushCardOpen.value = false
        scope.launch { app.push.store.markCardShown() }
    }

    PushCardSheet(
        visible = open,
        onTurnOn = {
            close()
            phone.turn(true)
        },
        onNotNow = ::close,
    )
}

@Composable
fun PushCardSheet(visible: Boolean, onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    ZkConfirmSheet(
        visible = visible,
        title = PUSH_CARD_TITLE,
        message = PUSH_CARD_MESSAGE,
        confirmLabel = PUSH_CARD_TURN_ON,
        dismissLabel = PUSH_CARD_NOT_NOW,
        onConfirm = onTurnOn,
        onDismiss = onNotNow,
    )
}
