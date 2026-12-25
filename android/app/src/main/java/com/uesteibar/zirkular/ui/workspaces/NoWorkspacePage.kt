package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.uesteibar.zirkular.connect.ServerUrl
import com.uesteibar.zirkular.session.DeletedWorkspace
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkToastHost
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.ShellCarry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Answer { Waiting, None, Unreachable }

/** The deleted workspace that can come back; null from the moment the server's time for it is over. */
@Composable
private fun restorableNow(session: StoredSession): DeletedWorkspace? {
    val now = System::currentTimeMillis
    val restorable by produceState(session.restorable(now()), session) {
        value = session.restorable(now())
        value?.let {
            delay(it.restorableUntil - now())
            value = null
        }
    }
    return restorable
}

/**
 * The app for someone in no workspace: they left or deleted the last one. A session from before
 * workspaces looks the same until the server is asked, so it is asked first.
 */
@Composable
fun NoWorkspacePage(
    session: StoredSession,
    carry: ShellCarry,
    actions: WorkspaceActions,
    /** False when the server does not answer. */
    onRefresh: suspend () -> Boolean,
    onSignOut: () -> Unit,
) {
    var tries by remember { mutableIntStateOf(0) }
    var answer by remember(tries) { mutableStateOf(Answer.Waiting) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Again on each return to the app: an invite is accepted in the browser, and no stream tells this page.
    LifecycleResumeEffect(tries) {
        scope.launch {
            if (onRefresh()) answer = Answer.None else if (answer == Answer.Waiting) answer = Answer.Unreachable
        }
        onPauseOrDispose {}
    }
    val server = ServerUrl.display(session.server)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (answer == Answer.Waiting) {
            ZkSpinner()
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (answer == Answer.None) {
                    ZkEmptyState(
                        icon = ZkIcons.Box,
                        title = "You are in no workspace",
                        message = "Create one, or ask someone for an invite link.",
                        actionLabel = "Create a workspace",
                        onAction = { creating = true },
                    )
                    restorableNow(session)?.let {
                        Spacer(Modifier.height(12.dp))
                        ZkButton("Restore ${it.name}", onClick = { actions.restore(it) }, kind = ZkButtonKind.Secondary)
                    }
                } else {
                    ZkEmptyState(
                        icon = ZkIcons.WifiOff,
                        title = "Cannot reach $server",
                        message = "Your workspaces are not known on this phone yet.",
                        actionLabel = "Try again",
                        onAction = { tries++ },
                    )
                }
                Spacer(Modifier.height(4.dp))
                ZkButton("Sign out", onClick = onSignOut, kind = ZkButtonKind.Text)
            }
        }
        ZkToastHost(carry.toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding(), bottomPadding = 16.dp)
        WorkspaceFormSheet(
            visible = creating,
            editing = null,
            host = server,
            writeRefusedReason = null,
            scope = carry.writeScope,
            onSubmit = actions::create,
            onDismiss = { creating = false },
        )
    }
}
