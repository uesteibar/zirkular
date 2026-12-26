package com.uesteibar.zirkular.ui.pickers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.icons.ZkIcons

private const val LABEL = "Connect an agent…"

/** Opens the connect sheet over what is on screen. */
private val LocalConnectAgent = staticCompositionLocalOf<(() -> Unit)?> { null }

/** The box of the app shell: every assignee list inside it can open the connect sheet with [onConnect]. */
@Composable
fun ConnectAgentBox(onConnect: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalConnectAgent provides onConnect) { Box(modifier, content = content) }
}

/**
 * What the last row of an assignee list does: close the list, then open the connect sheet with the keyboard
 * down. Read it outside the picker's card, which is composed away from the shell.
 */
@Composable
internal fun rememberConnectAgent(onDismiss: () -> Unit): (() -> Unit)? {
    val connect = LocalConnectAgent.current ?: return null
    val focus = LocalFocusManager.current
    return {
        onDismiss()
        focus.clearFocus()
        connect()
    }
}

internal fun showsConnectAgentRow(query: String): Boolean = LABEL.contains(query.trim(), ignoreCase = true)

/** The last row of a list that sets an assignee, under a line that sets it apart from the people. */
internal fun LazyListScope.connectAgentRow(query: String, connect: (() -> Unit)?) {
    if (connect == null || !showsConnectAgentRow(query)) return
    item("connect-agent") {
        Column {
            ZkDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            ZkPickerRow(LABEL, connect, icon = ZkIcons.Plug)
        }
    }
}
