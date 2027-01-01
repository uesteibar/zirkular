package com.uesteibar.zirkular.ui.lists

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AgentActivity
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.icons.AGENT_CORNER
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.theme.Zk

/** How far outside the avatar the claim ring reaches, and how wide its line is. */
private val RING_OUT = 3.5.dp
private val RING_LINE = 1.5.dp

/** The badge, the edge of surface colour around it, and how far past the avatar the badge reaches. */
private val BADGE = 11.dp
private val BADGE_EDGE = 2.dp
private val BADGE_OVERHANG = 4.dp
private const val BADGE_TURN_MS = 1100
private const val ARC_SWEEP = 240f

/**
 * The avatar of a card or row of [issue]: who has it, the ring of a claim and the badge of what the agent does now.
 * [surface] is what lies behind it.
 */
@Composable
fun AssigneeAvatar(issue: Issue, view: Replica, nowMs: Long, surface: Color, modifier: Modifier = Modifier) {
    val state = assigneeState(issue, activityOf(issue, nowMs), view.members, nowMs)
    IssueAvatarWithClaim(
        member = issue.assigneeId?.let { view.members[it] },
        hasActiveClaim = state.claimed,
        modifier = modifier,
        activity = state.activity,
        surface = surface,
        description = state.words,
    )
}

/**
 * Assignee avatar (human initials/photo, agent glyph, or dashed ring when unassigned) with a ring around it while
 * someone holds the issue and a badge while its agent works or waits, as on the web. [description] says both.
 */
@Composable
fun IssueAvatarWithClaim(
    member: Member?,
    hasActiveClaim: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    activity: String? = null,
    surface: Color = Zk.colors.surface,
    description: String? = null,
) {
    val c = Zk.colors
    Box(
        modifier
            .size(size)
            .semantics {
                if (description != null) contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        if (member != null) {
            ZkAvatar(member, size = size)
        } else {
            val ringColor = c.t4.copy(alpha = 0.7f)
            Canvas(Modifier.size(size)) {
                val stroke = 1.3.dp.toPx()
                val inset = 1.dp.toPx()
                drawCircle(
                    color = ringColor,
                    radius = (this.size.minDimension - stroke) / 2f - inset,
                    style = Stroke(
                        width = stroke,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.4.dp.toPx(), 2.2.dp.toPx())),
                    ),
                )
            }
        }
        if (hasActiveClaim) ClaimRing(around = size, agent = member?.isAgent == true)
        if (activity != null) {
            // Like the ring it takes no room: it hangs over the corner.
            val out = BADGE_OVERHANG + BADGE_EDGE
            val corner = Modifier.align(Alignment.BottomEnd).offset(out, out).size(BADGE + BADGE_EDGE * 2)
            if (activity == AgentActivity.WORKING) WorkingBadge(surface, corner) else QueuedBadge(surface, corner)
        }
    }
}

/** The ring lies outside the avatar and takes no room of its own. It follows the avatar's corner. */
@Composable
private fun ClaimRing(around: Dp, agent: Boolean) {
    val color = Zk.colors.t3
    Canvas(Modifier.wrapContentSize(unbounded = true).size(around + RING_OUT * 2)) {
        val stroke = RING_LINE.toPx()
        val radius = if (agent) (around * AGENT_CORNER + RING_OUT).toPx() - stroke / 2 else size.minDimension / 2f
        drawRoundRect(
            color,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius),
            style = Stroke(stroke),
        )
    }
}

/** Filled, with an arc that turns. With animations off the arc stands still. */
@Composable
private fun WorkingBadge(surface: Color, modifier: Modifier) {
    val fill = Zk.colors.t1
    val turn by rememberInfiniteTransition(label = "badge").animateFloat(
        0f, 360f, infiniteRepeatable(tween(BADGE_TURN_MS, easing = LinearEasing)), label = "turn",
    )
    Canvas(modifier) {
        drawCircle(surface)
        drawCircle(fill, radius = BADGE.toPx() / 2)
        val radius = 2.6.dp.toPx()
        rotate(turn) {
            drawArc(
                surface, 0f, ARC_SWEEP, useCenter = false,
                topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/** Hollow, with the hands of a clock. Nothing moves. */
@Composable
private fun QueuedBadge(surface: Color, modifier: Modifier) {
    val ink = Zk.colors.t3
    Canvas(modifier) {
        val border = RING_LINE.toPx()
        drawCircle(surface)
        drawCircle(ink, radius = (BADGE.toPx() - border) / 2, style = Stroke(border))
        val hands = Path().apply {
            moveTo(center.x, center.y - 2.2.dp.toPx())
            lineTo(center.x, center.y + 0.2.dp.toPx())
            lineTo(center.x + 1.5.dp.toPx(), center.y + 1.2.dp.toPx())
        }
        drawPath(hands, ink, style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
