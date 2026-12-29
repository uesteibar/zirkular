package com.uesteibar.zirkular.ui.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.session.getStartedKey
import com.uesteibar.zirkular.ui.components.ZkMenuDivider
import com.uesteibar.zirkular.ui.components.ZkMenuLabel
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkMenuStepRow
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.setup.FirstSteps
import com.uesteibar.zirkular.ui.setup.SetUpRow

private const val TITLE = "Get started"
private const val HIDE = "Hide these steps"

/**
 * The steps the pill's menu shows in the workspace of [key], or null. Once what the server confirmed has all of
 * them done, [onMark] keeps that, so they do not come back.
 */
@Composable
fun rememberGetStarted(
    replica: ReplicaState,
    key: ReplicaKey,
    person: Person,
    marks: Map<String, GetStartedMark>?,
    onMark: (ReplicaKey, GetStartedMark) -> Unit,
): List<GetStartedStep>? {
    val name = getStartedKey(key)
    // The replica of the workspace just left says nothing of this one.
    val caughtUp = replica.caughtUp && replica.key == key
    val finished = remember(replica.base, caughtUp, person, marks, name) {
        marks != null && finishesGetStarted(getStartedSteps(replica.base, person), marks[name], caughtUp)
    }
    LaunchedEffect(finished, key) { if (finished) onMark(key, GetStartedMark.Finished) }
    return remember(replica.view, caughtUp, person, marks, name) { shownSteps(replica.view, caughtUp, person, marks, name) }
}

/** The menu has its own "Connect an agent" row: it stays out while the group's first step offers the same. */
fun showsConnectRow(steps: List<GetStartedStep>?): Boolean = steps?.firstOrNull { it.id == Step.Connect }?.done != false

private val Step.label: String
    get() = when (this) {
        Step.Connect -> "Connect an agent"
        Step.Project -> "Create a shared project"
        Step.Issue -> "Give it an issue"
    }

private val Step.icon
    get() = when (this) {
        Step.Connect -> ZkIcons.Plug
        Step.Project -> ZkIcons.Box
        Step.Issue -> ZkIcons.SquarePen
    }

/** Whether the pill's menu has a step for the person to take. On the page of the first steps they see it. */
fun hasStepsToTake(first: FirstSteps, getStarted: List<GetStartedStep>?, place: Place): Boolean =
    getStarted != null || (first.on?.isTurn == true && place != Place.GetStarted)

/** The steps at the top of the pill's menu: the way to the page of the first ones, or for everybody else the three. */
@Composable
fun ColumnScope.StepsMenu(first: FirstSteps, getStarted: List<GetStartedStep>?, onPage: () -> Unit, onStep: (Step) -> Unit, onHide: () -> Unit) {
    first.on?.let { SetUpRow(it, onPage) }
    getStarted?.let { GetStartedMenu(it, onStep, onHide) }
}

/** The group at the top of the pill's menu, closed off by a line. */
@Composable
private fun ColumnScope.GetStartedMenu(steps: List<GetStartedStep>, onOpen: (Step) -> Unit, onHide: () -> Unit) {
    ZkMenuLabel(TITLE)
    steps.forEach { step -> ZkMenuStepRow(step.id.icon, step.id.label, step.done, onClick = { onOpen(step.id) }) }
    ZkMenuRow(ZkIcons.X, HIDE, onClick = onHide)
    ZkMenuDivider()
}
