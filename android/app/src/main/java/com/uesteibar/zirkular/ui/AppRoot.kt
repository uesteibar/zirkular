package com.uesteibar.zirkular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.ui.connect.ConnectScreen
import com.uesteibar.zirkular.ui.shell.Shell
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

/** Connect while signed out (first launch, Sign out, any 401); the shell while signed in. */
@Composable
fun AppRoot(app: ZirkularApp) {
    val state by app.sessions.state.collectAsStateWithLifecycle()
    val link by app.pendingLink.collectAsStateWithLifecycle()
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
                // A pairing link only connects a phone that is signed out; signed in, it is dropped.
                LaunchedEffect(link) { if (link != null) app.pendingLink.value = null }
                Shell(session = s.session, onSignOut = { app.scope.launch { app.sessions.signOut() } })
            }
        }
    }
}
