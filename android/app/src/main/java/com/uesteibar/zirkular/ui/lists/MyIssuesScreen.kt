package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

/**
 * The `my` tab: issues assigned to the signed-in member, grouped by status in `LIST_ORDER`,
 * following Linear's anatomy (`f001`–`f012`) and `web/src/views/Lists.tsx`.
 */
@Composable
fun MyIssuesScreen(
    memberId: String,
    replica: ReplicaStore,
    uiState: ListsUiState,
    onOpenIssue: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onNewIssue: () -> Unit = {},
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nowMs = rememberNowMs()
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    val view = state.view
    val myIssues = remember(view, memberId) {
        issuesOf(view).filter { it.assigneeId == memberId }
    }
    val projects = remember(view, memberId) {
        projectsPersonalFirst(view, memberId)
    }

    val doneOpen = uiState.isDoneOpen(MY_SCOPE)
    val canceledOpen = uiState.isCanceledOpen(MY_SCOPE)

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Box(Modifier.fillMaxWidth()) {
            ZkTopBar(
                title = "My issues",
                actions = listOf(
                    ZkAction(ZkIcons.SquarePen, "New issue", onNewIssue),
                    ZkAction(ZkIcons.Ellipsis, "More") { menuOpen = true },
                ),
            )
            Box(Modifier.align(Alignment.BottomEnd)) {
                ZkPopoverMenu(expanded = menuOpen, onDismiss = { menuOpen = false }, alignEnd = true) {
                    PopoverSectionLabel("Display")
                    PopoverCheckItem(
                        label = "Show done issues",
                        icon = null,
                        checked = doneOpen,
                        onClick = { uiState.toggleDone(MY_SCOPE) },
                    )
                    PopoverCheckItem(
                        label = "Show canceled issues",
                        icon = null,
                        checked = canceledOpen,
                        onClick = { uiState.toggleCanceled(MY_SCOPE) },
                    )
                    if (projects.isNotEmpty()) {
                        ZkPopoverDivider()
                        PopoverSectionLabel("Projects")
                        ZkPopoverItem(
                            label = "All projects",
                            icon = ZkIcons.Kanban,
                            onClick = {
                                menuOpen = false
                                onOpenProject(ALL_SCOPE)
                            },
                        )
                        projects.forEach { project ->
                            PopoverProjectItem(project = project) {
                                menuOpen = false
                                onOpenProject(project.id)
                            }
                        }
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !state.ready && state.connection == ConnectionState.Connecting -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ZkSpinner()
                    }
                }
                !state.ready && state.connection == ConnectionState.Offline -> {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkReplicaOfflineState(
                                state = state,
                                onRetry = { scope.launch { replica.catchUp() } },
                            )
                        }
                        PillClearance()
                    }
                }
                myIssues.isEmpty() -> {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkEmptyState(
                                icon = ZkIcons.UserRound,
                                title = "No issues assigned to you",
                                message = "Issues assigned to you show up here.",
                            )
                        }
                        PillClearance()
                    }
                }
                else -> {
                    GroupedIssueList(
                        issues = myIssues,
                        view = view,
                        me = memberId,
                        nowMs = nowMs,
                        doneOpen = doneOpen,
                        canceledOpen = canceledOpen,
                        onToggleDone = { uiState.toggleDone(MY_SCOPE) },
                        onToggleCanceled = { uiState.toggleCanceled(MY_SCOPE) },
                        onOpenIssue = onOpenIssue,
                        showProjectIcon = true,
                        highlightedIssueKey = highlightedIssueKey,
                        onIssueLongPress = onIssueLongPress,
                    )
                }
            }
        }
    }
}
