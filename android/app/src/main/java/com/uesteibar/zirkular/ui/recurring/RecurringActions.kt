package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.UndoableWrite
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Names the message that offers to open a new recurring issue: it goes with the recurrence. */
fun recurrenceToast(id: String) = "recurrence:$id"

/** Deletes a recurring issue at once and offers Undo; a refusal of either says why. Its copies stay. */
fun deleteRecurringIssue(writes: ReplicaWrites, scope: CoroutineScope, toaster: Toaster, id: String, message: String? = null) {
    val handle = writes.deleteRecurrence(scope, id) ?: return
    toaster.dismiss(recurrenceToast(id))
    offerUndo(handle, message ?: handle.message, scope, toaster)
}

/** Says a write that ran at once, with Undo; a refusal of the write or of its Undo shows instead. */
fun offerUndo(handle: UndoableWrite<*>, message: String, scope: CoroutineScope, toaster: Toaster) {
    val withdraw = toaster.offer(message) {
        scope.launch {
            val undone = handle.undo()
            if (undone is WriteResult.Refused) toaster.show(undone.message)
        }
    }
    scope.launch {
        val sent = handle.await()
        if (sent is WriteResult.Refused) {
            toaster.show(sent.message)
            withdraw()
        }
    }
}

/** Pauses or resumes a recurring issue; a refusal says why. */
fun setRecurringPaused(writes: ReplicaWrites, scope: CoroutineScope, toaster: Toaster, id: String, paused: Boolean) {
    scope.launch {
        val r = writes.setRecurrencePaused(id, paused)
        if (r is WriteResult.Refused) toaster.show(r.message)
    }
}

/** The toast after Stop repeating on a copy. */
fun stoppedRepeatingMessage(title: String) = "$title stopped repeating"

/** The action on the toast that follows creating a recurring issue: it opens the recurring issue's page. */
const val OPEN_LABEL = "Open"

private const val RECURRING_CREATED = "Recurring issue created"

/** The toast after creating a recurring issue, with its first copy's day when the preview gave one. */
fun recurringCreatedMessage(firstDay: String?, today: LocalDate): String =
    RECURRING_CREATED + (firstDay?.let { " · first copy ${dayTitle(LocalDate.parse(it), today)}" } ?: "")
