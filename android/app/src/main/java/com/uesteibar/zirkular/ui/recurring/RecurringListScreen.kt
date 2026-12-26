package com.uesteibar.zirkular.ui.recurring

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.projectRecurrences
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val RECURRING = "Recurring"
private const val NEW_RECURRING = "New recurring issue"
private const val NO_ASSIGNEE = "No assignee"

/** What the Recurring list says first: what a recurring issue does in [projectName]. */
fun recurringLead(projectName: String) =
    "Each period creates a new issue in $projectName, due that day. One copy is open at a time; " +
        "periods that pass while it is open wait in a queue. Copies notify no one."

fun noRecurring(projectName: String) = "No recurring issues in $projectName."

/**
 * A project's recurring issues (`project/{id}/recurring`), reached from the project's `…` menu: title, rule, what
 * comes next and assignee; a row opens its page, its `…` pauses or deletes it. The web's `RecurringList`. What
 * comes next is the server's read, asked again whenever a recurrence or one of its copies changes.
 */
@Composable
fun RecurringListScreen(
    projectId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    reads: RecurrenceReads,
    toaster: Toaster,
    writeScope: CoroutineScope,
    onBack: () -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenRecurring: (projectId: String, id: String) -> Unit,
    onNewRecurring: (projectId: String) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val localScope = rememberCoroutineScope()
    val view = state.view
    val writeRefused = state.writeRefusedReason
    val canWrite = writeRefused == null
    val project = view.projects[projectId]
    val recurrences = remember(view, projectId) { projectRecurrences(view, projectId) }
    val stamp = remember(view, recurrences) { readsStamp(view, recurrences.map { it.id }.toSet()) }
    val progress by produceState<Map<String, Progress>?>(null, projectId, stamp) {
        // Offline or refused: what was read last stays.
        value = runCatching { reads.list(projectId).associate { it.id to it.progress() } }.getOrNull() ?: value
    }
    val today = LocalDate.now()

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(
            onBack = onBack,
            actions = if (project != null && canWrite) listOf(ZkAction(ZkIcons.Plus, NEW_RECURRING) { onNewRecurring(projectId) }) else emptyList(),
        )
        when {
            !state.ready && state.connection == ConnectionState.Offline -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkReplicaOfflineState(state = state, onRetry = { localScope.launch { replica.catchUp() } })
                }
                PillClearance()
            }
            !state.ready -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { ZkSpinner() }
            }
            project == null -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(
                        icon = ZkIcons.Box,
                        title = "Project not found",
                        message = "It may have been deleted or you no longer have access.",
                        actionLabel = "Go back",
                        onAction = onBack,
                    )
                }
                PillClearance()
            }
            else -> {
                RecurringHeader(project, onClickProject = { onOpenProject(project.id) })
                ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp))
                if (recurrences.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ZkEmptyState(
                            icon = ZkIcons.Repeat,
                            title = noRecurring(project.name),
                            actionLabel = if (canWrite) NEW_RECURRING else null,
                            onAction = if (canWrite) ({ onNewRecurring(projectId) }) else null,
                        )
                    }
                    PillClearance()
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = pillContentPadding(top = 4.dp, extraBottom = 12.dp),
                    ) {
                        items(recurrences, key = { it.id }) { rec ->
                            RecurringRow(
                                rec = rec,
                                state = recurringState(rec.paused, rec.tz, progress?.get(rec.id), today),
                                assignee = rec.template.assigneeId?.let { view.members[it] },
                                canWrite = canWrite,
                                onOpen = { onOpenRecurring(projectId, rec.id) },
                                onPaused = { setRecurringPaused(writes, writeScope, toaster, rec.id, it) },
                                onDelete = { deleteRecurringIssue(writes, writeScope, toaster, rec.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecurringHeader(project: Project, onClickProject: () -> Unit) {
    val c = Zk.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ZkDimens.page)
            .padding(top = 2.dp, bottom = 10.dp),
    ) {
        Row(
            Modifier
                .clickable(role = Role.Button, onClick = onClickProject)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkProjectIcon(project = project, size = 14.dp, tint = c.t3)
            ZkText(project.name, style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.height(2.dp))
        ZkText(RECURRING, Modifier.semantics { heading() }, style = Zk.type.title, color = c.t1)
        Spacer(Modifier.height(6.dp))
        ZkText(recurringLead(project.name), style = Zk.type.secondary, color = c.t2, maxLines = 4)
    }
}

@Composable
private fun RecurringRow(
    rec: Recurrence,
    state: RecurringState?,
    assignee: Member?,
    canWrite: Boolean,
    onOpen: () -> Unit,
    onPaused: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val c = Zk.colors
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = ZkDimens.page, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            ZkIcon(ZkIcons.Repeat, tint = c.t3, size = 16.dp)
        }
        Column(Modifier.weight(1f)) {
            ZkText(rec.template.title, color = if (rec.paused) c.t3 else c.t1)
            ZkText(rec.sentence, style = Zk.type.secondary, color = c.t3)
        }
        if (state != null) {
            Spacer(Modifier.width(10.dp))
            RecurringStateTag(state)
        }
        Spacer(Modifier.width(10.dp))
        if (assignee != null) {
            ZkAvatar(assignee, size = 18.dp)
        } else {
            ZkIcon(ZkIcons.UserRound, tint = c.t3, size = 18.dp, modifier = Modifier.semantics { contentDescription = NO_ASSIGNEE })
        }
        if (canWrite) {
            Box {
                ZkIconButton(ZkIcons.Ellipsis, "More", { menu = true }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp, tint = c.t2)
                RecurrenceMenu(menu, { menu = false }, rec.paused, onPaused, onDelete)
            }
        } else {
            Spacer(Modifier.width(10.dp))
        }
    }
}

@Composable
private fun RecurringStateTag(state: RecurringState) {
    val c = Zk.colors
    val icon = when (state.kind) {
        RecurringState.Kind.Paused -> ZkIcons.Pause
        RecurringState.Kind.Queued -> ZkIcons.Repeat
        else -> null
    }
    val color = when (state.kind) {
        RecurringState.Kind.Queued -> c.t1
        RecurringState.Kind.Next -> c.t2
        else -> c.t3
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (icon != null) ZkIcon(icon, tint = color, size = 13.dp)
        ZkText(
            state.text,
            style = if (state.kind == RecurringState.Kind.Queued) Zk.type.secondary.copy(fontWeight = FontWeight.Medium) else Zk.type.secondary,
            color = color,
        )
    }
}
