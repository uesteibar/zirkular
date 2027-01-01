package com.uesteibar.zirkular.ui.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.of
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** What agents do now, for every row and card under the shell. */
val LocalAgentActivities = compositionLocalOf<List<AgentActivity>> { emptyList() }

/** What the agent of [issue] does now, if it is known to do anything. */
@Composable
fun activityOf(issue: Issue, nowMs: Long): AgentActivity? = LocalAgentActivities.current.of(issue, nowMs)

/** The spinner or the hourglass alone. It says nothing to a screen reader: the words beside it do. */
@Composable
fun ActivityGlyph(activity: AgentActivity, size: Dp, color: Color, modifier: Modifier = Modifier) {
    if (activity.working) ZkSpinner(modifier, color, size) else ZkIcon(ZkIcons.Hourglass, modifier, color, size)
}
