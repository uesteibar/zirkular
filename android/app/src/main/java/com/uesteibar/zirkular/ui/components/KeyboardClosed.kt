package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** How long a turn of the phone may keep the keyboard away before it counts as closed: it is back in some 150 ms. */
internal const val BACK_AFTER_TURN_MS = 1000L

/** Whether the keyboard is [shown], in a window this wide: another [width] means that the phone was turned or unfolded. */
internal data class KeyboardRoom(val shown: Boolean, val width: Int)

/** Does [action] when the keyboard is closed while the page of [key] is shown. */
@Composable
internal fun OnKeyboardClosed(key: Any?, action: () -> Unit) {
    val keyboard = WindowInsets.ime
    val density by rememberUpdatedState(LocalDensity.current)
    val width by rememberUpdatedState(LocalConfiguration.current.screenWidthDp)
    val latest by rememberUpdatedState(action)
    LaunchedEffect(key, keyboard) {
        snapshotFlow { KeyboardRoom(keyboard.getBottom(density) > 0, width) }.onKeyboardClosed { latest() }
    }
}

/**
 * Turning the phone hides the keyboard and shows it again at once. That closes nothing: a field that lost the caret to
 * it would leave the next keys to the page, where Enter presses Back.
 */
internal suspend fun Flow<KeyboardRoom>.onKeyboardClosed(action: () -> Unit) {
    var last: KeyboardRoom? = null
    var open = false
    var turning = false
    collectLatest { now ->
        if (now.width != last?.width) turning = open
        else if (now.shown) turning = false
        last = now
        if (now.shown) {
            open = true
        } else if (open) {
            if (turning) delay(BACK_AFTER_TURN_MS)
            open = false
            action()
        }
    }
}
