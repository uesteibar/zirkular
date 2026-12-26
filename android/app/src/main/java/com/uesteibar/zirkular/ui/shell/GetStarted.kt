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

/** The group at the top of the pill's menu, closed off by a line. */
@Composable
fun ColumnScope.GetStartedMenu(steps: List<GetStartedStep>, onOpen: (Step) -> Unit, onHide: () -> Unit) {
    ZkMenuLabel(TITLE)
    steps.forEach { step -> ZkMenuStepRow(step.id.icon, step.id.label, step.done, onClick = { onOpen(step.id) }) }
    ZkMenuRow(ZkIcons.X, HIDE, onClick = onHide)
    ZkMenuDivider()
}
