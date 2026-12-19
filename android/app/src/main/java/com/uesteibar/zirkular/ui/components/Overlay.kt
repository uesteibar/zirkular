package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.uesteibar.zirkular.ui.theme.Zk

/**
 * A full-screen window over the app for sheets and picker cards. The platform's dim and
 * window animations are off: the content draws its own scrim and motion from [transition]
 * (true while shown), and the window stays until the exit motion has finished.
 */
@Composable
internal fun ZkOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable (transition: Transition<Boolean>) -> Unit,
) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = visible
    if (!state.currentState && !state.targetState) return
    val dark = Zk.colors.isDark
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setDimAmount(0f)
            window.setWindowAnimations(0)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        content(rememberTransition(state, label = "overlay"))
    }
}
