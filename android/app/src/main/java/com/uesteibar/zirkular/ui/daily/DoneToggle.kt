package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.replica.lockOwner
import com.uesteibar.zirkular.replica.mayMoveTo
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.ui.pickers.StatusStep
import com.uesteibar.zirkular.ui.pickers.statusStep

/** What a tap on a row's round check does, in Daily and in the home-screen widget alike. */
sealed interface DoneToggle {
    /** Someone else's agent owns the issue (law 13); [message] is the server's refusal, or null with nothing to say. */
    data class Refused(val message: String?) : DoneToggle

    /** The move needs a sheet first: closing open sub-issues along, or the note a move into Waiting carries. */
    data class Ask(val target: String, val step: StatusStep) : DoneToggle

    data class Send(val target: String) : DoneToggle
}

/**
 * An open issue goes to Done; a closed one goes back to [previousStatus] (the status it had before the check),
 * or to Todo when that is unknown. [undoing] is a tap that takes the check back: into Waiting it asks for no note.
 */
fun doneToggle(view: Replica, issue: Issue, me: String, previousStatus: String?, undoing: Boolean = false): DoneToggle {
    val target = if (isClosed(issue.status)) reopenStatusFor(previousStatus) else IssueStatus.Done.wire
    if (!mayMoveTo(view, issue, me, target)) {
        return DoneToggle.Refused(lockOwner(view, issue, me)?.let { ownedMessage(it.name) })
    }
    return when (val step = statusStep(view, issue, me, target)) {
        StatusStep.Send -> DoneToggle.Send(target)
        StatusStep.AskNote -> if (undoing) DoneToggle.Send(target) else DoneToggle.Ask(target, step)
        else -> DoneToggle.Ask(target, step)
    }
}
