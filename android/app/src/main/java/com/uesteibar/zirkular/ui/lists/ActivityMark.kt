package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.of
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** What agents do now, for every row and card under the shell. */
val LocalAgentActivities = compositionLocalOf<List<AgentActivity>> { emptyList() }

/** What the agent of [issue] does now, if it is known to do anything. */
@Composable
fun activityOf(issue: Issue, nowMs: Long): AgentActivity? = LocalAgentActivities.current.of(issue, nowMs)

/** The word for the state, as marks say it. */
fun activityLabel(activity: AgentActivity): String = if (activity.working) "Working" else "Queued"

/** The spinner or the hourglass alone. It says nothing to a screen reader: the words beside it do. */
@Composable
fun ActivityGlyph(activity: AgentActivity, size: Dp, color: Color, modifier: Modifier = Modifier) {
    if (activity.working) ZkSpinner(modifier, color, size) else ZkIcon(ZkIcons.Hourglass, modifier, color, size)
}

/** A turn runs now, or work waits for a free slot: the icon alone on rows, with its word on board cards. */
@Composable
fun ActivityMark(issue: Issue, nowMs: Long, compact: Boolean) {
    val activity = activityOf(issue, nowMs) ?: return
    val c = Zk.colors
    val label = activityLabel(activity)
    val color = if (activity.working) c.t1 else c.t3
    if (compact) {
        ActivityGlyph(activity, if (activity.working) 16.dp else 14.dp, color, Modifier.semantics { contentDescription = label })
        return
    }
    val box = if (activity.working) {
        Modifier.clip(RoundedCornerShape(6.dp)).background(c.sel).padding(horizontal = 6.dp, vertical = 2.dp)
    } else {
        Modifier.padding(end = 4.dp, top = 2.dp, bottom = 2.dp)
    }
    Row(box, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        ActivityGlyph(activity, 12.dp, color)
        val style = Zk.type.caption
        ZkText(label, style = if (activity.working) style.copy(fontWeight = FontWeight.Medium) else style, color = color)
    }
}
