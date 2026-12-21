package com.uesteibar.zirkular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.ui.components.ZkOverlayHost
import com.uesteibar.zirkular.ui.connect.ConnectScreen
import com.uesteibar.zirkular.ui.shell.PairLinkSheet
import com.uesteibar.zirkular.ui.shell.PairLinkViewModel
import com.uesteibar.zirkular.ui.shell.Shell
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

/** Connect while signed out (first launch, Sign out, any 401); the shell while signed in. */
@Composable
fun AppRoot(app: ZirkularApp) {
    val state by app.sessions.state.collectAsStateWithLifecycle()
    val link by app.pendingLink.collectAsStateWithLifecycle()
    val issueLink by app.pendingIssue.collectAsStateWithLifecycle()
    val shellLink by app.pendingShellLink.collectAsStateWithLifecycle()
    val requestLink by app.pendingRequest.collectAsStateWithLifecycle()
    ZkOverlayHost {
        Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
            when (val s = state) {
                SessionState.Loading -> Unit
                is SessionState.SignedOut -> ConnectScreen(
                    sessions = app.sessions,
                    signedOutBecause = s.reason,
                    link = link,
                    onLinkTaken = { app.pendingLink.value = null },
                )
                is SessionState.SignedIn -> {
                    // Signed in, a pairing link asks before it replaces this phone's session.
                    val links = viewModel { PairLinkViewModel(app.sessions) }
                    LaunchedEffect(link) {
                        link?.let {
                            links.open(it)
                            app.pendingLink.value = null
                        }
                    }
                    // A new session starts the shell afresh: its pages belong to the old one.
                    key(s.session.token) {
                        Shell(
                            session = s.session,
                            replica = app.replica,
                            writes = app.writes,
                            api = app.sessions.api,
                            savedLayouts = app.savedLayouts,
                            onPersistLayout = app::persistLayout,
                            savedShowSubIssues = app.savedShowSubIssues,
                            onPersistShowSubIssues = app::persistShowSubIssues,
                            onRefreshSession = { app.scope.launch { app.sessions.refresh() } },
                            onSignOut = { app.scope.launch { app.sessions.signOut() } },
                            openIssue = issueLink,
                            onIssueOpened = { app.pendingIssue.value = null },
                            openLink = shellLink,
                            onLinkOpened = { app.pendingShellLink.value = null },
                            notices = app.notices,
                            openRequest = requestLink,
                            onRequestOpened = { app.pendingRequest.value = null },
                        )
                    }
                    PairLinkSheet(links)
                }
            }
        }
    }
}
