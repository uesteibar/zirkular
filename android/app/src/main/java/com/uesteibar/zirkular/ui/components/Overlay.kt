package com.uesteibar.zirkular.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkTheme

/**
 * Holds active [ZkOverlay] entries so sheets, pickers and confirm cards render inside the
 * activity's own window in open order rather than spawning separate [Dialog] windows.
 * Staying in one window avoids Android's window-focus handoff, which otherwise restarts or
 * drops the soft keyboard whenever a picker opens or closes.
 */
@Stable
internal class ZkOverlayHostState {
    internal class Entry(val id: Long, val content: @Composable () -> Unit)

    private var nextId = 0L
    internal val entries = mutableStateListOf<Entry>()

    fun add(content: @Composable () -> Unit): Entry = Entry(++nextId, content).also { entries += it }

    fun remove(entry: Entry) {
        entries.remove(entry)
    }
}

internal val LocalZkOverlayHost = staticCompositionLocalOf<ZkOverlayHostState?> { null }

/** Root host that renders every [ZkOverlay] above [content] inside the same window. */
@Composable
fun ZkOverlayHost(content: @Composable () -> Unit) {
    val host = remember { ZkOverlayHostState() }
    CompositionLocalProvider(LocalZkOverlayHost provides host) {
        Box(Modifier.fillMaxSize()) {
            content()
            host.entries.forEach { entry ->
                key(entry.id) { entry.content() }
            }
        }
    }
}

/**
 * A full-screen layer over the app for sheets and picker cards. When inside a [ZkOverlayHost],
 * it mounts in the same window so focus transfers cleanly without dropping the keyboard; without
 * a host (such as standalone previews) it falls back to a frameless [Dialog]. Content draws its
 * own scrim and motion from [transition] (true while shown) and stays until the exit finishes.
 */
@Composable
internal fun ZkOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable (transition: Transition<Boolean>) -> Unit,
) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = visible
    val active = state.currentState || state.targetState
    val host = LocalZkOverlayHost.current
    if (host == null) {
        if (!active) return
        DialogOverlay(state, onDismiss, content)
        return
    }
    val latestVisible by rememberUpdatedState(visible)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestContent by rememberUpdatedState(content)
    val latestDark by rememberUpdatedState(Zk.colors.isDark)
    DisposableEffect(host, active) {
        if (!active) {
            onDispose {}
        } else {
            val entry = host.add {
                ZkTheme(dark = latestDark) {
                    BackHandler(enabled = latestVisible) { latestOnDismiss() }
                    latestContent(rememberTransition(state, label = "overlay"))
                }
            }
            onDispose { host.remove(entry) }
        }
    }
}

@Composable
private fun DialogOverlay(
    state: MutableTransitionState<Boolean>,
    onDismiss: () -> Unit,
    content: @Composable (transition: Transition<Boolean>) -> Unit,
) {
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
