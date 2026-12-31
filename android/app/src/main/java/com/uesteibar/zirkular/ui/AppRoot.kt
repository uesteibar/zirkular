package com.uesteibar.zirkular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.replicaKey
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.components.LocalToastFloors
import com.uesteibar.zirkular.ui.components.ZkOverlayHost
import com.uesteibar.zirkular.ui.connect.ConnectScreen
import com.uesteibar.zirkular.ui.lists.LocalAgentActivities
import com.uesteibar.zirkular.ui.shell.PairLinkSheet
import com.uesteibar.zirkular.ui.shell.PairLinkViewModel
import com.uesteibar.zirkular.ui.shell.Shell
import com.uesteibar.zirkular.ui.shell.ShellCarry
import com.uesteibar.zirkular.ui.shell.rememberShellCarry
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.workspaces.NoWorkspacePage
import com.uesteibar.zirkular.ui.workspaces.WorkspaceActions
import kotlinx.coroutines.launch

/** Connect while signed out (first launch, Sign out, any 401); the shell while signed in. */
@Composable
fun AppRoot(app: ZirkularApp) {
    val state by app.sessions.state.collectAsStateWithLifecycle()
    val link by app.pendingLink.collectAsStateWithLifecycle()
    val pageLink by app.links.pending.collectAsStateWithLifecycle()
    val replica = app.replica.state.collectAsStateWithLifecycle()
    val replicaKey by remember { derivedStateOf { replica.value.key } }
    val activities by remember { derivedStateOf { replica.value.activities } }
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
                        val carry = rememberShellCarry()
                        val workspace = s.session.workspace
                        val actions = remember(carry) { WorkspaceActions(app.workspaceWrites, app.writes, carry, app.links::open) }
                        // Before the toast that says where the phone is now, which gives way to an Undo.
                        DeletedToast(s.session, actions)
                        SwitchedToast(workspace, carry)
                        // So does another workspace, once the replica is its own.
                        if (workspace == null) {
                            NoWorkspacePage(
                                session = s.session,
                                carry = carry,
                                actions = actions,
                                onRefresh = app.sessions::refresh,
                                onSignOut = { app.scope.launch { app.sessions.signOut() } },
                            )
                        } else if (replicaKey == s.session.replicaKey) key(workspace.id) {
                            // Its bars at the foot say where they start, so messages stay above them.
                            CompositionLocalProvider(LocalToastFloors provides carry.toasts.floors, LocalAgentActivities provides activities) {
                                Shell(
                                    session = s.session,
                                    carry = carry,
                                    waiting = app.waiting.state,
                                    onOpenWorkspace = { slug -> app.scope.launch { app.sessions.openWorkspace(slug) } },
                                    replica = app.replica,
                                    // Bound here: a toast of these pages outlives a switch, and its Undo stays in this workspace.
                                    writes = remember { app.writes.here() },
                                    drafts = app.drafts,
                                    workspaceActions = actions,
                                    api = app.sessions.api,
                                    pulse = app.pulse,
                                    savedViews = app.savedViews,
                                    onPersistView = app::persistView,
                                    savedScopes = app.savedScopes,
                                    onPersistScope = app::persistScope,
                                    savedLayouts = app.savedLayouts,
                                    onPersistLayout = app::persistLayout,
                                    savedShowSubIssues = app.savedShowSubIssues,
                                    onPersistShowSubIssues = app::persistShowSubIssues,
                                    savedGetStarted = app.savedGetStarted,
                                    onPersistGetStarted = app::persistGetStarted,
                                    keptSteps = app.keptSteps,
                                    pushCard = app.pushCard,
                                    whatsNew = app.whatsNew,
                                    updates = app.updates,
                                    onRefreshSession = { app.scope.launch { app.sessions.refresh() } },
                                    onSignOut = { app.scope.launch { app.sessions.signOut() } },
                                    // The shell of the workspace being left must not take a link into the next one.
                                    openLink = pageLink?.takeIf { it.workspace == null || it.workspace == s.session.workspace?.slug },
                                    onLinkOpened = app.links::taken,
                                    notices = app.notices,
                                )
                            }
                        }
                    }
                    PairLinkSheet(links)
                }
            }
        }
    }
}

/** Offers to restore a deleted workspace in the one that is open; with none open, the page has a button for it. */
@Composable
private fun DeletedToast(session: StoredSession, actions: WorkspaceActions) {
    LaunchedEffect(session.workspace?.id, session.deleted) {
        if (session.workspace != null) session.restorable(System.currentTimeMillis())?.let(actions::offerRestore)
    }
}

/** Says where the phone is now, or what took it there. */
@Composable
private fun SwitchedToast(workspace: Workspace?, carry: ShellCarry) {
    var last by remember { mutableStateOf(workspace) }
    LaunchedEffect(workspace?.id) {
        val left = last
        last = workspace
        if (left?.id == workspace?.id) return@LaunchedEffect
        val arrival = carry.arrival
        carry.arrival = null
        when {
            arrival != null -> carry.toasts.show(arrival)
            left == null || workspace == null -> Unit
            else -> carry.toasts.show("Switched to ${workspace.name}")
        }
    }
}
