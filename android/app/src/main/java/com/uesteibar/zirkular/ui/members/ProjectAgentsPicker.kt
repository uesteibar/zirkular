package com.uesteibar.zirkular.ui.members

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.ALL_AGENTS_ROW
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.choosesAgents
import com.uesteibar.zirkular.replica.isOpenToAllAgents
import com.uesteibar.zirkular.replica.listedAgents
import com.uesteibar.zirkular.replica.pickerSelection
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkOverlay
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkSearchField
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkToastHost
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Multi-select picker card for a project's allowed agents (`web/src/shell/allowedAgents.tsx` +
 * `06-agent-access-picker-dark.png`). ZIR-89 can call this composable directly from a project's
 * `⋯` menu, or navigate to the `project/{id}/agents` route which hosts it.
 */
@Composable
fun ProjectAgentsPicker(
    projectId: String,
    visible: Boolean,
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    onDismiss: () -> Unit,
    writeScope: CoroutineScope? = null,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val localScope = rememberCoroutineScope()
    val scope = writeScope ?: localScope
    var query by rememberSheetQuery(visible)

    val view = state.view
    val project = view.projects[projectId]
    val me = view.members[meId]
    val canChange = project != null && choosesAgents(project, me)
    val writeRefused = state.writeRefusedReason
    val interactive = canChange && writeRefused == null

    fun onPick(pickId: String) {
        val target = project ?: return
        if (!interactive) return
        val handle = writes.pickAllowedAgent(scope, target.id, pickId) ?: return
        val withdraw = toastState.showUndo(handle.message) {
            scope.launch {
                val undoRes = handle.undo()
                if (undoRes is WriteResult.Refused) {
                    toastState.show(undoRes.message)
                }
            }
        }
        scope.launch {
            val res = handle.await()
            if (res is WriteResult.Refused) {
                toastState.show(res.message)
                withdraw()
            }
        }
    }

    ZkOverlay(visible, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f) else tween(140) },
            label = "agentsPicker",
        ) { if (it) 1f else 0f }
        val scrim = if (c.isDark) c.scrim.copy(alpha = c.scrim.alpha * 0.7f) else Color.Black.copy(alpha = 0.07f)

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p }
                    .background(scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                Modifier
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .graphicsLayer {
                        alpha = p
                        val s = lerp(0.96f, 1f, p)
                        scaleX = s
                        scaleY = s
                        translationY = (1f - p) * -12.dp.toPx()
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = 1f, color = c.sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 12.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkText("Allowed agents", Modifier.weight(1f), style = Zk.type.heading)
                    ZkIconButton(ZkIcons.X, "Close", onDismiss, look = ZkButtonLook.Filled)
                }
                ZkSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    placeholder = "Find an agent…",
                )

                if (writeRefused != null) {
                    ZkWriteDisabledNote(
                        reason = writeRefused,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }

                if (project == null) {
                    ZkText(
                        text = "Project not found.",
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                        style = Zk.type.secondary,
                        color = c.t3,
                    )
                } else {
                    val selected = pickerSelection(view, project).toSet()
                    val needle = query.trim().lowercase()
                    val showAllRow = needle.isEmpty() || "all agents".contains(needle)
                    val agents = activeMembers(view, Member.KIND_AGENT)
                        .filter { needle.isEmpty() || it.name.lowercase().contains(needle) }
                    val open = isOpenToAllAgents(project)
                    val activeListed = listedAgents(view, project)
                    val footerNote = when {
                        !canChange -> "Only the project owner can change allowed agents."
                        open -> "Every agent can use this project, and new agents will too."
                        activeListed.isNotEmpty() -> "New agents will not see ${project.name}."
                        else -> "No agents can use ${project.name}."
                    }

                    LazyColumn(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(bottom = 12.dp),
                    ) {
                        if (showAllRow) {
                            item(key = ALL_AGENTS_ROW) {
                                ZkPickerRow(
                                    label = "All agents",
                                    icon = ZkIcons.Plug,
                                    selected = ALL_AGENTS_ROW in selected,
                                    modifier = Modifier.alpha(if (interactive) 1f else 0.5f),
                                    onClick = { onPick(ALL_AGENTS_ROW) },
                                )
                            }
                        }
                        if (agents.isNotEmpty()) {
                            item(key = "hdr-agents") {
                                ZkText(
                                    text = "Agents",
                                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
                                    style = Zk.type.secondary,
                                    color = c.t3,
                                )
                            }
                            items(agents, key = { it.id }) { agent ->
                                ZkPickerRow(
                                    label = agent.name,
                                    leading = { ZkAvatar(agent, size = 22.dp) },
                                    selected = agent.id in selected,
                                    modifier = Modifier.alpha(if (interactive) 1f else 0.5f),
                                    onClick = { onPick(agent.id) },
                                )
                            }
                        }
                        if (!showAllRow && agents.isEmpty()) {
                            item(key = "no-match") {
                                ZkText(
                                    text = "No agent with that name.",
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                                    style = Zk.type.secondary,
                                    color = c.t3,
                                )
                            }
                        }
                        item(key = "footer-note") {
                            ZkText(
                                text = footerNote,
                                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 6.dp),
                                style = Zk.type.secondary,
                                color = c.t3,
                                maxLines = 3,
                            )
                        }
                    }
                }
            }

            // Render active Undo toasts inside the picker's dialog window so they stay crisp & tappable.
            ZkToastHost(
                state = toastState,
                modifier = Modifier.align(Alignment.BottomCenter),
                bottomPadding = 24.dp,
                isOverlay = true,
            )
        }
    }
}

/**
 * Route wrapper for `project/{id}/agents` (exposed so ZIR-89 or deep routes can navigate to it).
 */
@Composable
fun ProjectAgentsRoute(
    projectId: String,
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    onDismiss: () -> Unit,
    writeScope: CoroutineScope? = null,
) {
    Box(Modifier.fillMaxSize().background(Zk.colors.bg))
    ProjectAgentsPicker(
        projectId = projectId,
        visible = true,
        meId = meId,
        replica = replica,
        writes = writes,
        toastState = toastState,
        onDismiss = onDismiss,
        writeScope = writeScope,
    )
}
