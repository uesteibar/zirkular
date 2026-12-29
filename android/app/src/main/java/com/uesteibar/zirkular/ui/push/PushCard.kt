package com.uesteibar.zirkular.ui.push

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet

internal const val PUSH_CARD_TITLE = "Get notified when an agent needs you"
internal const val PUSH_CARD_MESSAGE = "A push tells you when a request, a mention or a reply is waiting, or an issue is due. You can change this any time on your profile."
internal const val PUSH_CARD_TURN_ON = "Turn on"
internal const val PUSH_CARD_NOT_NOW = "Not now"

/**
 * Shown once, when it is its turn ([PushCardTurn]). "Turn on" asks the system for the permission
 * (Android 13+) and registers; "Not now" leaves push off until it is turned on in the Notifications section.
 */
@Composable
fun PushCard(onToast: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as ZirkularApp
    val open by app.pushCard.isOpen.collectAsStateWithLifecycle()
    val phone = rememberPushPhone(onProblem = onToast)

    PushCardSheet(
        visible = open,
        onTurnOn = {
            app.pushCard.close()
            phone.turn(true)
        },
        onNotNow = app.pushCard::close,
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
