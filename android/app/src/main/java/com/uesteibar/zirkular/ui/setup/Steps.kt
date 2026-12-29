package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.session.getStartedKey
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.ui.shell.Person

internal const val ALL_DONE = "You are set up"

/** The first steps, for the person on this phone. */
sealed interface Steps {
    /** Until the server was heard, a workspace may look empty that is not. */
    data object Unknown : Steps

    /** They are not for this person, or they are over. */
    data object Off : Steps

    data class On(val s: SetUp, val where: At) : Steps {
        val rows: List<Row> = rows(s)

        /** The name of the step to do now. */
        val next: String = rows.getOrNull(where.row)?.text ?: ALL_DONE
        val done: Int = rows.count { it.state == RowState.Done }

        /** Whether it goes on only when the person does something. */
        val isTurn: Boolean = rows.getOrNull(where.row)?.state == RowState.Next
    }
}

/** Who has the phone, and what it keeps of them; the maps are null until they are read. */
data class OnPhone(val key: ReplicaKey, val person: Person, val kept: Map<String, Kept>?, val marks: Map<String, GetStartedMark>?) {
    val mine: Kept? get() = kept?.get(setUpKey(key))
    val mark: GetStartedMark? get() = marks?.get(getStartedKey(key))
}

/** The answer that is on the screen and that the server does not have for good. */
private fun heldAnswer(replica: ReplicaState): String? {
    val answered = replica.view.requests.values.filter { it.state == AgentRequest.ANSWERED }
    if (answered.isEmpty()) return null
    val told = replica.told.requests
    return answered.find { told[it.id]?.state == AgentRequest.PENDING }?.id
}

fun stepsOf(replica: ReplicaState, phone: OnPhone, now: Long): Steps {
    val kept = phone.mine
    if (!phone.person.owner || kept?.over == true) return Steps.Off
    val isRead = phone.kept != null && phone.marks != null && replica.key == phone.key && replica.ready
    if (!isRead || (kept == null && !replica.caughtUp)) return Steps.Unknown
    if (!isSetUp(replica.view, ForWhom(phone.person, began = kept != null, phone.mark))) return Steps.Off
    val s = read(replica.view, Reader(phone.person.me, kept?.way, now, phone.key.server, heldAnswer(replica)))
    return Steps.On(s, at(s))
}

/** Whether the page opens now without a tap: on the first visit. [isFree]: nothing is being read. */
fun opensByItself(steps: Steps, kept: Kept?, mark: GetStartedMark?, isFree: Boolean): Boolean =
    steps is Steps.On && kept == null && mark != GetStartedMark.Hidden && isFree
