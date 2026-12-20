package com.uesteibar.zirkular.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Drop
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Debug builds show the Sync debug page in the pill's menu, next to Components. */
object SyncDebug {
    const val AVAILABLE = true
}

@Composable
fun SyncDebugScreen(
    replica: ReplicaStore,
    writes: ReplicaWrites,
    onOpenRoute: (String) -> Unit = {},
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var probeBusy by rememberSaveable { mutableStateOf(false) }
    var probeLog by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(title = "Sync debug")
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ZkDimens.page),
        ) {
            StatusCard(state)

            Spacer(Modifier.height(16.dp))
            SectionHeading("Controls")
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ZkButton(
                    label = "Drop cache",
                    onClick = { scope.launch { replica.dropCache() } },
                    kind = ZkButtonKind.Secondary,
                )
                ZkButton(
                    label = if (state.simulatedOffline) "Go online" else "Simulate offline",
                    onClick = { replica.setSimulatedOffline(!state.simulatedOffline) },
                    kind = if (state.simulatedOffline) ZkButtonKind.Primary else ZkButtonKind.Secondary,
                )
                ZkButton(
                    label = "Catch up",
                    onClick = { scope.launch { replica.catchUp() } },
                    kind = ZkButtonKind.Secondary,
                )
            }

            Spacer(Modifier.height(20.dp))
            SectionHeading("Replica counts")
            Spacer(Modifier.height(8.dp))
            CountsCard(state)

            Spacer(Modifier.height(20.dp))
            SectionHeading("Write probe")
            Spacer(Modifier.height(8.dp))
            ZkWriteDisabledNote(state.writeRefusedReason)
            if (state.writeRefusedReason != null) Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ZkButton(
                    label = "Create + comment + move",
                    onClick = {
                        scope.launch {
                            probeBusy = true
                            probeLog = runRoundTripProbe(replica, writes)
                            probeBusy = false
                        }
                    },
                    kind = ZkButtonKind.Primary,
                    enabled = state.writeRefusedReason == null && !probeBusy,
                    busy = probeBusy,
                )
                ZkButton(
                    label = "Move agent issue",
                    onClick = {
                        scope.launch {
                            probeBusy = true
                            probeLog = runOwnershipRefusalProbe(replica, writes)
                            probeBusy = false
                        }
                    },
                    kind = ZkButtonKind.Secondary,
                    enabled = state.writeRefusedReason == null && !probeBusy,
                )
                if (state.writeRefusedReason != null) {
                    ZkButton(
                        label = "Probe offline refusal",
                        onClick = {
                            scope.launch {
                                val res = writes.createLabel("offline-probe")
                                probeLog = when (res) {
                                    is WriteResult.Ok -> "Unexpectedly succeeded"
                                    is WriteResult.Refused -> "Refused (offline=${res.offline}): ${res.message}"
                                }
                            }
                        },
                        kind = ZkButtonKind.Text,
                    )
                }
            }
            if (probeLog != null) {
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Zk.colors.wash)
                        .border(1.dp, Zk.colors.line, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                ) {
                    ZkText(
                        probeLog.orEmpty(),
                        style = Zk.type.mono,
                        color = Zk.colors.t2,
                        maxLines = 16,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionHeading("Project agent access (ZIR-88)")
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.view.projects.values.sortedBy { it.createdAt }.forEach { project ->
                    ZkButton(
                        label = "${project.key} agents",
                        onClick = { onOpenRoute("project/${project.id}/agents") },
                        kind = ZkButtonKind.Secondary,
                    )
                }
            }

            Spacer(Modifier.height(ZkDimens.pillClearance + 48.dp))
        }
    }
}

@Composable
private fun SectionHeading(title: String) {
    ZkText(title, Modifier.semantics { heading() }, style = Zk.type.secondary, color = Zk.colors.t3)
}

@Composable
private fun StatusCard(state: ReplicaState) {
    val c = Zk.colors
    val connectionLabel = when (state.connection) {
        ConnectionState.Live -> "Live"
        ConnectionState.Connecting -> "Connecting"
        ConnectionState.Offline -> if (state.simulatedOffline) "Offline (simulated)" else "Offline"
    }
    val startLabel = when (val src = state.lastStartSource) {
        null -> "Pending"
        else -> "${src.name}${state.lastLoadMs?.let { " (${it} ms)" }.orEmpty()}"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.sheet)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        MetricRow("Connection", connectionLabel)
        ZkDivider()
        MetricRow("Seq", state.seq.toString(), mono = true)
        ZkDivider()
        MetricRow("Start", startLabel, mono = true)
        ZkDivider()
        MetricRow("Snapshots", state.snapshotCount.toString(), mono = true)
        ZkDivider()
        MetricRow("Last save", state.lastSaveMs?.let { "$it ms" } ?: "—", mono = true)
        ZkDivider()
        MetricRow("In-flight overlays", state.overlays.size.toString(), mono = true)
        ZkDivider()
        MetricRow("Last error", state.lastError ?: "None")
    }
}

@Composable
private fun CountsCard(state: ReplicaState) {
    val c = Zk.colors
    val r = state.view
    val rows = listOf(
        "Issues" to r.issues.size,
        "Comments" to r.comments.values.sumOf { it.size },
        "Projects" to r.projects.size,
        "Epics" to r.epics.size,
        "Labels" to r.labels.size,
        "Members" to r.members.size,
        "Requests" to r.requests.size,
        "Links" to r.links.size,
        "Mentions" to r.mentions.size,
        "Files" to r.files.size,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.sheet)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        rows.forEachIndexed { idx, (label, count) ->
            MetricRow(label, count.toString(), mono = true)
            if (idx < rows.lastIndex) ZkDivider()
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String, mono: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(label, style = Zk.type.secondary, color = Zk.colors.t3)
        ZkText(
            value,
            style = if (mono) Zk.type.mono else Zk.type.secondary,
            color = Zk.colors.t1,
            maxLines = 2,
        )
    }
}

private suspend fun runRoundTripProbe(replica: ReplicaStore, writes: ReplicaWrites): String {
    val lines = mutableListOf<String>()
    val project = replica.state.value.view.projects.values.firstOrNull { it.ownerId == null }
        ?: replica.state.value.view.projects.values.firstOrNull()
        ?: return "No project in replica"

    // 1. Create issue (optimistic then confirmed)
    val expectedKey = "${project.key}-${project.nextNumber}"
    val createJob = kotlinx.coroutines.coroutineScope {
        val deferred = async {
            writes.createIssue(NewIssue(projectId = project.id, title = "Sync probe issue", status = IssueStatus.Todo.wire))
        }
        val sawOptimistic = withTimeoutOrNull(1_000) {
            replica.state.first { it.overlays.isNotEmpty() || expectedKey in it.view.issues }
            expectedKey in replica.state.value.view.issues && expectedKey !in replica.state.value.base.issues
        } ?: false
        val result = deferred.await()
        sawOptimistic to result
    }
    val (sawOptCreate, created) = createJob
    val key = when (created) {
        is WriteResult.Refused -> return "Create refused: ${created.message}"
        is WriteResult.Ok -> {
            val targetSeq = created.events.maxOfOrNull { it.seq } ?: 0L
            withTimeoutOrNull(3_000) { replica.state.first { it.seq >= targetSeq && it.overlays.isEmpty() } }
            lines += "Create ${created.value.key}: opt=$sawOptCreate -> confirmed seq=${replica.state.value.seq}"
            created.value.key
        }
    }

    // 2. Comment (optimistic local=true then confirmed local=false)
    val commentJob = kotlinx.coroutines.coroutineScope {
        val deferred = async { writes.addComment(key, "Probe comment from Android") }
        val sawOptComment = withTimeoutOrNull(1_000) {
            replica.state.first { s -> s.view.comments[key].orEmpty().any { it.local } }
            true
        } ?: false
        val result = deferred.await()
        sawOptComment to result
    }
    val (sawOptComment, commented) = commentJob
    when (commented) {
        is WriteResult.Refused -> return (lines + "Comment refused: ${commented.message}").joinToString("\n")
        is WriteResult.Ok -> {
            val targetSeq = commented.events.maxOfOrNull { it.seq } ?: 0L
            withTimeoutOrNull(3_000) { replica.state.first { it.seq >= targetSeq && it.overlays.isEmpty() } }
            val confirmed = replica.state.value.base.comments[key].orEmpty().lastOrNull()
            lines += "Comment $key: optLocal=$sawOptComment -> confirmed id=${confirmed?.id} local=${confirmed?.local}"
        }
    }

    // 3. Move to in_progress (optimistic then confirmed)
    val moveJob = kotlinx.coroutines.coroutineScope {
        val deferred = async { writes.moveIssue(key, Drop(status = IssueStatus.InProgress.wire)) }
        val sawOptMove = withTimeoutOrNull(1_000) {
            replica.state.first { s -> s.view.issues[key]?.status == IssueStatus.InProgress.wire }
            replica.state.value.base.issues[key]?.status != IssueStatus.InProgress.wire
        } ?: false
        val result = deferred.await()
        sawOptMove to result
    }
    val (sawOptMove, moved) = moveJob
    when (moved) {
        is WriteResult.Refused -> lines += "Move refused: ${moved.message}"
        is WriteResult.Ok -> {
            val targetSeq = moved.events.maxOfOrNull { it.seq } ?: 0L
            withTimeoutOrNull(3_000) { replica.state.first { it.seq >= targetSeq && it.overlays.isEmpty() } }
            lines += "Move $key: opt=$sawOptMove -> confirmed status=${replica.state.value.base.issues[key]?.status} seq=${replica.state.value.seq}"
        }
    }
    return lines.joinToString("\n")
}

private suspend fun runOwnershipRefusalProbe(replica: ReplicaStore, writes: ReplicaWrites): String {
    val r = replica.state.value.view
    val agentIssue = r.issues.values.firstOrNull { issue ->
        val assignee = issue.assigneeId?.let { r.members[it] }
        assignee?.isAgent == true && issue.status != IssueStatus.Done.wire
    } ?: return "No issue assigned to an agent in replica"

    val beforeStatus = agentIssue.status
    val result = writes.moveIssue(agentIssue.key, Drop(status = IssueStatus.Done.wire))
    delay(50)
    val afterStatus = replica.state.value.view.issues[agentIssue.key]?.status
    return when (result) {
        is WriteResult.Ok -> "Unexpectedly moved ${agentIssue.key} to done"
        is WriteResult.Refused ->
            "Refused ${agentIssue.key} ($beforeStatus -> done)\nRolled back to: $afterStatus (overlays=${replica.state.value.overlays.size})\nServer: ${result.message}"
    }
}
