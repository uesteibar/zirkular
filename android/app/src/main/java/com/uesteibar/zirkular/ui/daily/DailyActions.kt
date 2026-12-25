package com.uesteibar.zirkular.ui.daily

import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.WAITING_QUESTION
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.isClosed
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
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

private const val CIRCLE_FILL_HOLD_MS = 190L
internal const val FOLD_EXIT_MS = 210L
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
    private val actions = PropertyActions(writes, toasts, writeScope)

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

    fun setDue(issueKey: String, to: Due?) {
        val refused = replica.state.value.writeRefusedReason
        if (refused != null) {
            toasts.show(refused)
            return
        }
        actions.setDue(issueKey, to)
    }

    /** The quick days of the sheet: an issue with a time keeps it. */
    fun moveToDay(issueKey: String, day: String?) {
        val issue = replica.state.value.view.issues[issueKey] ?: return
        setDue(issueKey, day?.let { Due(it, dueOf(issue, ZoneId.systemDefault())?.time) })
    }

    fun toggleDone(issue: Issue, view: Replica, me: String) {
        if (issue.key in completing) return
        val refused = replica.state.value.writeRefusedReason
        if (refused != null) {
            toasts.show(refused)
            return
        }
        val wasOpen = !isClosed(issue.status)
        when (val toggle = doneToggle(view, issue, me, uiState.previousStatusBeforeDone(issue.key))) {
            is DoneToggle.Refused -> toggle.message?.let { toasts.show(it) }
            is DoneToggle.Ask -> when (val step = toggle.step) {
                is StatusStep.AskClose -> pendingClose = PendingClose(issue = issue, target = toggle.target, plan = step)
                StatusStep.AskNote -> pendingWaiting = PendingWaiting(issueKey = issue.key, target = toggle.target)
                StatusStep.Send -> commitToggleAnimated(issue, toggle.target, wasOpen)
            }
            is DoneToggle.Send -> commitToggleAnimated(issue, toggle.target, wasOpen)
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

    /** The Waiting move still asking for its note, for the saved state. */
    internal fun savedWaiting(): List<String> = pendingWaiting?.let { listOf(it.issueKey, it.target) }.orEmpty()

    internal fun restoreWaiting(saved: List<String>) {
        if (saved.size == 2) pendingWaiting = PendingWaiting(saved[0], saved[1])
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
    val controller = remember(replica, writes, toasts, uiState, writeScope, animScope) {
        DailyActionController(replica, writes, toasts, uiState, writeScope, animScope)
    }
    rememberSaveable(
        saver = listSaver(save = { controller.savedWaiting() }, restore = { controller.apply { restoreWaiting(it) } }),
    ) { controller }
    return controller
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
            controller.moveToDay(key, day)
        },
        onOpenFullPicker = {
            val key = controller.dateSheetKey ?: sheetIssue?.key ?: return@DailyDateSheet
            controller.openFullPicker(key)
        },
        onDismiss = controller::dismissDateSheet,
    )

    val fullKey = controller.fullPickerKey
    val fullIssue = fullKey?.let { view.issues[it] }
    val zone = rememberNow().zone
    DueDatePickerCard(
        visible = fullIssue != null,
        due = fullIssue?.let { dueOf(it, zone) },
        refused = writeRefusedReason,
        onPick = { to ->
            if (fullKey != null) controller.setDue(fullKey, to)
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
    var note by rememberSaveable(waiting) { mutableStateOf("") }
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
