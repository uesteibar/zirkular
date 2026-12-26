package com.uesteibar.zirkular.ui.move

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.MovePreview
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.replica.subIssues
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

const val MOVE_LABEL = "Move to project…"

/** A move that waits for a yes, because sub-issues go with the issue. Each ask is its own, so none reuses a preview. */
class PendingMove(val key: String, val from: String, val to: String)

/** What "Move to project…" has open: the picker for one issue, then the question when sub-issues go along. */
class ProjectMoveState {
    var picking by mutableStateOf<String?>(null)
        private set
    var asking by mutableStateOf<PendingMove?>(null)
        private set

    fun pick(key: String) {
        asking = null
        picking = key
    }

    fun ask(move: PendingMove) {
        picking = null
        asking = move
    }

    fun close() {
        picking = null
        asking = null
    }

    companion object {
        /** The picker comes back after the process died. The question after it has nothing typed to lose. */
        val Saver = listSaver<ProjectMoveState, String>(
            save = { listOfNotNull(it.picking) },
            restore = { saved -> ProjectMoveState().apply { saved.firstOrNull()?.let(::pick) } },
        )
    }
}

/**
 * "Move to project…", mounted once in the shell for the issue's ⋯ menu and the long press on a row. An issue without
 * sub-issues moves on the pick; with them, a sheet says first what the server's preview says goes and stays.
 */
@Composable
fun ProjectMoveHost(
    state: ProjectMoveState,
    keys: KeyMoves,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    me: String,
    toasts: ZkToastState,
    writeScope: CoroutineScope,
) {
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val view = replicaState.view

    /** Moves, and says so with an Undo. Returns what the server refused with, if it did. */
    suspend fun move(key: String, to: String): String? {
        // Read before the move: by the answer, another workspace may be on screen.
        val project = writes.view().projects[to]?.name.orEmpty()
        val result = writes.moveToProject(key, to)
        if (result is WriteResult.Refused) return result.message
        val done = (result as WriteResult.Ok).value
        val went = done.moved.issues.map { KeyMove(it.from, it.to) }
        keys.add(went)
        toasts.show(
            movedToast(project, done.issue.key, went.size - 1),
            actionLabel = "Undo",
            onAction = {
                writeScope.launch {
                    when (val back = writes.undoMove(key)) {
                        is WriteResult.Ok -> keys.add(went.map { KeyMove(it.to, it.from) })
                        is WriteResult.Refused -> toasts.show(back.message, icon = ZkIcons.X)
                    }
                }
            },
            icon = ZkIcons.FolderInput,
        )
        return null
    }

    ProjectPicker(state, view, me) { key, to ->
        val from = view.issues[key]?.projectId
        when {
            from == null || from == to -> state.close()
            subIssues(view, key).isNotEmpty() -> state.ask(PendingMove(key, from, to))
            else -> {
                state.close()
                writeScope.launch { move(key, to)?.let { toasts.show(it, icon = ZkIcons.X) } }
            }
        }
    }

    // Kept after the sheet closes, so that it leaves with what it said.
    var shown by remember { mutableStateOf<PendingMove?>(null) }
    val asking = state.asking
    if (asking != null) shown = asking
    val pending = shown ?: return
    var preview by remember(pending) { mutableStateOf<MovePreview?>(null) }
    var problem by remember(pending) { mutableStateOf<String?>(null) }
    var moving by remember(pending) { mutableStateOf(false) }

    LaunchedEffect(pending) {
        when (val read = writes.movePreview(pending.key, pending.to)) {
            is WriteResult.Ok -> preview = read.value
            is WriteResult.Refused -> problem = read.message
        }
    }

    val count = preview?.issues?.size
    ZkConfirmSheet(
        visible = asking != null,
        title = "Move ${pending.key} to ${view.projects[pending.to]?.name.orEmpty()}?",
        onDismiss = { state.close() },
        confirmLabel = if (count == null) "Move issues" else "Move $count issues",
        onConfirm = {
            moving = true
            problem = null
            writeScope.launch {
                problem = move(pending.key, pending.to)
                moving = false
                if (problem == null && state.asking === pending) state.close()
            }
        },
        busy = moving,
        enabled = preview != null,
        problem = problem,
        body = preview?.let { read -> { MoveFacts(moveFacts(view, read, pending.from, pending.to)) } },
    )
}

@Composable
private fun ProjectPicker(state: ProjectMoveState, view: Replica, me: String, onPick: (String, String) -> Unit) {
    var last by remember { mutableStateOf("") }
    val picking = state.picking
    if (picking != null) last = picking
    var query by rememberSheetQuery(picking != null)
    val current = view.issues[last]?.projectId
    val projects = projectsPersonalFirst(view, me)
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) || it.key.contains(query.trim(), ignoreCase = true) }
    val title = "Move $last to…"
    ZkPickerCard(picking != null, title, { state.close() }, query, { query = it }, searchPlaceholder = title) {
        items(projects.size, key = { projects[it].id }) { i ->
            val p = projects[i]
            ZkPickerRow(p.name, { onPick(last, p.id) }, selected = p.id == current, leading = { ZkProjectIcon(p) })
        }
    }
}

private fun iconFor(fact: FactIcon) = when (fact) {
    FactIcon.Subs -> ZkIcons.Layers
    FactIcon.Sub -> null
    FactIcon.Keys -> ZkIcons.Hash
    FactIcon.Epic -> ZkIcons.Layers
    FactIcon.Link -> ZkIcons.Unlink
    FactIcon.Member -> ZkIcons.UserRound
    FactIcon.Request -> ZkIcons.MessageSquare
    FactIcon.Private -> ZkIcons.Eye
}

/** The sheet's list: one fact a line with its icon, the sub-issues indented under their line. */
@Composable
private fun MoveFacts(facts: List<MoveFact>) {
    val c = Zk.colors
    facts.forEach { fact ->
        val icon = iconFor(fact.icon)
        val text = buildAnnotatedString {
            fact.runs.forEach { run ->
                if (run.strong) withStyle(SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)) { append(run.text) }
                else append(run.text)
            }
        }
        Row(Modifier.padding(top = if (icon == null) 4.dp else 12.dp)) {
            if (icon != null) {
                ZkIcon(icon, Modifier.padding(top = 1.dp), tint = c.t3, size = 16.dp)
                Spacer(Modifier.width(10.dp))
            } else {
                Spacer(Modifier.width(26.dp))
            }
            BasicText(text, Modifier.weight(1f), style = Zk.type.secondary.copy(color = c.t2))
        }
    }
}
