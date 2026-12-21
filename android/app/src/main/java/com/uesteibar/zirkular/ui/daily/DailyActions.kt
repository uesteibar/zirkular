package com.uesteibar.zirkular.ui.daily

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.WAITING_QUESTION
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.replica.lockOwner
import com.uesteibar.zirkular.replica.mayMoveTo
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.pickers.DueDatePickerCard
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.StatusStep
import com.uesteibar.zirkular.ui.pickers.Toaster
import com.uesteibar.zirkular.ui.pickers.statusStep
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val CIRCLE_FILL_HOLD_MS = 190L
private const val FOLD_EXIT_MS = 210L
private const val WAITING_NOTE_LIMIT = 500

/**
 * Coordinates Daily row actions (checkbox / right-swipe Done toggle, left-swipe date sheet, full
 * date picker, ownership refusal, sub-issue close confirm, and Waiting note gate) using the shared
 * [PropertyActions] write & Undo pipeline.
 */
@Stable
class DailyActionController(
    private val replica: ReplicaStore,
    private val writes: ReplicaWrites,
    private val toasts: Toaster,
    private val uiState: ListsUiState,
    private val writeScope: CoroutineScope,
    private val animScope: CoroutineScope,
) {
    private val actions = PropertyActions(replica, writes, toasts, writeScope)

    /** Issue key -> target status currently animating its filled circle before folding away. */
    var completing by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Issue keys currently folding vertically away before committing the status write. */
    var folding by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Issue key whose quick due-date sheet is open. */
    var dateSheetKey by mutableStateOf<String?>(null)
        private set

    /** Issue key whose full calendar date picker ("Pick date…") is open. */
    var fullPickerKey by mutableStateOf<String?>(null)
        private set

    /** Pending confirmation when marking Done a parent with open sub-issues. */
    internal var pendingClose by mutableStateOf<PendingClose?>(null)
        private set

    /** Pending Waiting-note prompt if reopening a Done issue whose previous status was Waiting. */
    internal var pendingWaiting by mutableStateOf<PendingWaiting?>(null)
        private set

    fun openDateSheet(issueKey: String) {
        fullPickerKey = null
        dateSheetKey = issueKey
    }

    fun dismissDateSheet() {
        dateSheetKey = null
    }

    fun openFullPicker(issueKey: String) {
        dateSheetKey = null
        fullPickerKey = issueKey
    }

    fun dismissFullPicker() {
        fullPickerKey = null
    }

    fun setDue(issueKey: String, day: String?, today: LocalDate) {
        val refused = replica.state.value.writeRefusedReason
        if (refused != null) {
            toasts.show(refused)
            return
        }
        actions.setDue(issueKey, day, today)
    }

    fun toggleDone(issue: Issue, view: Replica, me: String) {
        if (issue.key in completing) return
        val refused = replica.state.value.writeRefusedReason
        if (refused != null) {
            toasts.show(refused)
            return
        }
        val wasOpen = !isClosed(issue.status)
        val target = if (wasOpen) {
            IssueStatus.Done.wire
        } else {
            reopenStatusFor(uiState.previousStatusBeforeDone(issue.key))
        }

        // Agent ownership check (Law 13): show the existing owned refusal, nothing changes.
        if (!mayMoveTo(view, issue, me, target)) {
            val owner = lockOwner(view, issue, me)
            if (owner != null) toasts.show(ownedMessage(owner.name))
            return
        }

        when (val step = statusStep(view, issue, me, target)) {
            is StatusStep.AskClose -> {
                pendingClose = PendingClose(issue = issue, target = target, plan = step)
                return
            }
            StatusStep.AskNote -> {
                pendingWaiting = PendingWaiting(issueKey = issue.key, target = target)
                return
            }
            StatusStep.Send -> commitToggleAnimated(issue, target, wasOpen)
        }
    }

    internal fun confirmPendingClose() {
        val pending = pendingClose ?: return
        pendingClose = null
        val view = replica.state.value.view
        val stayNote = stayClause(pending.plan, view)
        uiState.rememberStatusBeforeDone(pending.issue.key, pending.issue.status)
        actions.setStatus(
            key = pending.issue.key,
            to = pending.target,
            closeSubIssues = true,
            stayNote = stayNote,
        )
    }

    internal fun dismissPendingClose() {
        pendingClose = null
    }

    internal fun confirmPendingWaiting(note: String) {
        val pending = pendingWaiting ?: return
        pendingWaiting = null
        uiState.clearPreviousStatus(pending.issueKey)
        actions.setStatus(key = pending.issueKey, to = pending.target, note = note)
    }

    internal fun dismissPendingWaiting() {
        pendingWaiting = null
    }

    private fun commitToggleAnimated(issue: Issue, target: String, wasOpen: Boolean) {
        val key = issue.key
        val before = issue.status
        val toastText = if (wasOpen) {
            "Done · $key"
        } else {
            "${STATUS_LABEL[target] ?: target} · $key"
        }
        completing = completing + (key to target)
        animScope.launch {
            delay(CIRCLE_FILL_HOLD_MS)
            folding = folding + key
            delay(FOLD_EXIT_MS)
            if (wasOpen) {
                uiState.rememberStatusBeforeDone(key, before)
            } else {
                uiState.clearPreviousStatus(key)
            }
            actions.setStatus(key = key, to = target, toast = toastText)
            completing = completing - key
            folding = folding - key
        }
    }

    internal data class PendingClose(val issue: Issue, val target: String, val plan: StatusStep.AskClose)
    internal data class PendingWaiting(val issueKey: String, val target: String)
}

@Composable
fun rememberDailyActionController(
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toasts: Toaster,
    uiState: ListsUiState,
    writeScope: CoroutineScope,
): DailyActionController {
    val animScope = rememberCoroutineScope()
    return remember(replica, writes, toasts, uiState, writeScope, animScope) {
        DailyActionController(replica, writes, toasts, uiState, writeScope, animScope)
    }
}

/** Renders the Daily overlays: quick date sheet, full date picker, sub-issue close confirm, and Waiting note. */
@Composable
fun DailyActionOverlays(
    controller: DailyActionController,
    view: Replica,
    today: LocalDate,
    writeRefusedReason: String?,
) {
    val sheetIssue = controller.dateSheetKey?.let { view.issues[it] }
    DailyDateSheet(
        issue = sheetIssue,
        today = today,
        writeRefusedReason = writeRefusedReason,
        onPickDate = { day ->
            val key = controller.dateSheetKey ?: sheetIssue?.key ?: return@DailyDateSheet
            controller.setDue(key, day, today)
        },
        onOpenFullPicker = {
            val key = controller.dateSheetKey ?: sheetIssue?.key ?: return@DailyDateSheet
            controller.openFullPicker(key)
        },
        onDismiss = controller::dismissDateSheet,
    )

    val fullKey = controller.fullPickerKey
    val fullIssue = fullKey?.let { view.issues[it] }
    DueDatePickerCard(
        visible = fullIssue != null,
        currentDueDate = fullIssue?.dueDate,
        refused = writeRefusedReason,
        today = today,
        onPick = { day ->
            if (fullKey != null) controller.setDue(fullKey, day, today)
        },
        onDismiss = controller::dismissFullPicker,
    )

    val close = controller.pendingClose
    ZkConfirmSheet(
        visible = close != null,
        title = close?.let { "Mark ${it.issue.key} Done?" } ?: "",
        message = close?.let { closeSentence(it.issue.title, it.plan, view) },
        confirmLabel = "Mark Done",
        dismissLabel = "Keep open",
        onConfirm = controller::confirmPendingClose,
        onDismiss = controller::dismissPendingClose,
    )

    val waiting = controller.pendingWaiting
    var note by remember(waiting) { mutableStateOf("") }
    ZkPickerCard(
        visible = waiting != null,
        title = waiting?.let { "Move ${it.issueKey} to Waiting" } ?: "",
        onDismiss = controller::dismissPendingWaiting,
        query = note,
        onQueryChange = { note = it.take(WAITING_NOTE_LIMIT) },
        searchPlaceholder = "The staging deploy, from ops",
    ) {
        item("question") {
            ZkText(
                WAITING_QUESTION,
                Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                style = Zk.type.secondary,
                color = Zk.colors.t3,
                maxLines = 2,
            )
        }
        item("move") {
            ZkPickerRow(
                "Move to Waiting",
                onClick = { if (note.isNotBlank()) controller.confirmPendingWaiting(note.trim()) },
                modifier = if (note.isBlank()) Modifier.alpha(0.4f) else Modifier,
                icon = ZkIcons.Check,
            )
        }
    }
}

private fun countSubs(n: Int) = "$n sub-issue${if (n == 1) "" else "s"}"

private fun agentsOf(stay: List<Issue>, r: Replica): String =
    stay.map { r.members[it.assigneeId]?.short ?: "an agent" }.distinct().joinToString(" and ")

private fun stayClause(plan: StatusStep.AskClose, r: Replica): String? =
    if (plan.stay.isEmpty()) null
    else "${plan.stay.size} assigned to ${agentsOf(plan.stay, r)} stay${if (plan.stay.size == 1) "s" else ""} open"

private fun closeSentence(title: String, plan: StatusStep.AskClose, r: Replica): String {
    val body = when {
        plan.stay.isEmpty() -> {
            val n = plan.close.size
            "${countSubs(n)} ${if (n == 1) "is" else "are"} still open. ${if (n == 1) "It" else "They"} will close too."
        }
        plan.close.isEmpty() -> {
            val n = plan.stay.size
            "${countSubs(n)} ${if (n == 1) "is" else "are"} still open, assigned to ${agentsOf(plan.stay, r)}. ${if (n == 1) "It stays" else "They stay"} open."
        }
        else -> "${plan.close.size} will close. ${stayClause(plan, r)}."
    }
    return "$title has open sub-issues. $body You can undo it."
}
