package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Progress
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.WaitingOn
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.ctxmenu.awaitIssueLongPress
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.TABULAR
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.delay

/** Lightweight ticking clock (every 30s) so active/stale claims and 24h Done summaries stay current. */
@Composable
fun rememberNowMs(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/**
 * Assignee avatar (human initials/photo, agent glyph, or dashed ring when unassigned) with a
 * dotted ring around it while someone holds the issue, as on the web. A stale claim shows nothing.
 */
@Composable
fun IssueAvatarWithClaim(
    member: Member?,
    hasActiveClaim: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
) {
    val c = Zk.colors
    Box(
        modifier
            .size(size)
            .semantics {
                if (hasActiveClaim) contentDescription = "Active claim"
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
    }
}

/** The ring lies outside the avatar and takes no room of its own. */
@Composable
private fun ClaimRing(around: Dp, agent: Boolean) {
    val color = Zk.colors.t2
    Canvas(Modifier.wrapContentSize(unbounded = true).size(around + 6.dp)) {
        val stroke = 1.5.dp.toPx()
        val radius = if (agent) 9.dp.toPx() else size.minDimension / 2f
        drawRoundRect(
            color,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius),
            style = Stroke(stroke, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 3.dp.toPx()))),
        )
    }
}

/** Pause mark: a quiet pause glyph on rows (ZIR-88 demo) and a quiet pill on board cards. */
@Composable
fun PausedMark(compact: Boolean, modifier: Modifier = Modifier) {
    val c = Zk.colors
    if (compact) {
        ZkIcon(
            ZkIcons.Pause,
            modifier = modifier,
            tint = c.t3,
            size = 14.dp,
            contentDescription = "Paused",
        )
    } else {
        Row(
            modifier
                .clip(RoundedCornerShape(6.dp))
                .background(c.wash)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ZkIcon(ZkIcons.Pause, tint = c.t2, size = 12.dp)
            ZkText("Paused", style = Zk.type.caption, color = c.t2)
        }
    }
}

/** "2/5" sub-issues finished: a bare mark on rows, a pill on board cards. */
@Composable
fun SubProgressMark(progress: Progress, compact: Boolean) {
    val count = "${progress.done}/${progress.total}"
    if (compact) {
        val c = Zk.colors
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ZkIcon(ZkIcons.CircleDot, tint = c.t3, size = 12.dp, contentDescription = "Sub-issues")
            ZkText(count, style = Zk.type.secondary.copy(fontFeatureSettings = TABULAR), color = c.t3)
        }
    } else {
        CardMetaPill(text = count, icon = ZkIcons.CircleDot)
    }
}

/** Waiting mark: solid ink when waiting on me, outlined when waiting on someone else. */
@Composable
fun WaitingMark(
    waiting: WaitingOn,
    whoShort: String?,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    if (compact) {
        val bg = if (waiting.mine) c.ink else c.wash
        val fg = if (waiting.mine) c.onInk else c.t2
        Box(
            modifier
                .size(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(bg),
            contentAlignment = Alignment.Center,
        ) {
            ZkIcon(
                ZkIcons.Inbox,
                tint = fg,
                size = 12.dp,
                contentDescription = if (waiting.mine) "Waiting for you" else "Waiting",
            )
        }
    } else {
        val shape = RoundedCornerShape(6.dp)
        val bg = if (waiting.mine) c.ink else c.surface
        val fg = if (waiting.mine) c.onInk else c.t2
        val borderMod = if (waiting.mine) Modifier else Modifier.border(1.dp, c.line2, shape)
        val label = if (waiting.mine) "Waiting" else "Waiting · ${whoShort.orEmpty()}"
        Row(
            modifier
                .clip(shape)
                .background(bg)
                .then(borderMod)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ZkIcon(ZkIcons.Inbox, tint = fg, size = 12.dp)
            ZkText(label, style = Zk.type.caption, color = fg)
        }
    }
}

/**
 * Compact ~50 dp issue row matching Linear's anatomy (`f001`–`f012`), the web's phone row CSS,
 * and the ZIR-88 claim ring & pause mark.
 */
@Composable
fun IssueRowItem(
    issue: Issue,
    view: Replica,
    marks: IssueMarksIndex,
    nowMs: Long,
    showProjectIcon: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onLongPress: ((CtxMenuAnchor) -> Unit)? = null,
    onStatusClick: (() -> Unit)? = null,
    statusOverride: IssueStatus? = null,
    statusScale: Float = 1f,
    dueLabel: String? = null,
    dueOverdue: Boolean = false,
    dimmed: Boolean = false,
    showRecurring: Boolean = false,
    showAssignee: Boolean = true,
) {
    val c = Zk.colors
    val haptic = LocalHapticFeedback.current
    val status = statusOverride ?: issueStatusOf(issue.status)
    val assignee = issue.assigneeId?.let { view.members[it] }
    val hasActiveClaim = activeClaim(issue, nowMs) != null
    val isPaused = !issue.pausedBy.isNullOrEmpty()
    val waiting = marks.waitingByIssue[issue.key]
    val isBlocked = issue.key in marks.hasOpenBlockers
    val parentTitle = marks.parentTitleByChild[issue.key]
    val subProgress = marks.subProgressByParent[issue.key]
    val project = if (showProjectIcon) view.projects[issue.projectId] else null

    val coordHolder = remember { RowCoordHolder() }
    val latestKey by rememberUpdatedState(issue.key)
    val latestOnLongPress by rememberUpdatedState(onLongPress)

    val longPressMod = if (onLongPress != null) {
        Modifier
            .semantics {
                onLongClick(label = "Issue actions") {
                    val coords = coordHolder.coords?.takeIf { it.isAttached } ?: return@onLongClick false
                    val rect = coords.boundsInRoot()
                    latestOnLongPress?.invoke(CtxMenuAnchor(latestKey, rect, rect.center))
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitIssueLongPress(down) ?: return@awaitEachGesture
                    val coords = coordHolder.coords?.takeIf { it.isAttached } ?: return@awaitEachGesture
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    latestOnLongPress?.invoke(
                        CtxMenuAnchor(
                            key = latestKey,
                            boundsInRoot = coords.boundsInRoot(),
                            pressInRoot = coords.localToRoot(longPress.position),
                        ),
                    )
                    // Consume the rest of the press on Initial so clickable never fires onClick on release.
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                    }
                }
            }
    } else {
        Modifier
    }

    val startPadding = if (onStatusClick != null) 10.dp else ZkDimens.page
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .onPlaced { coordHolder.coords = it }
            .then(if (highlighted) Modifier.background(c.sel) else Modifier)
            .then(longPressMod)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = startPadding, end = ZkDimens.page, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onStatusClick != null) {
            val actionLabel = if (isClosedStatus(issue.status)) "Mark not done" else "Mark done"
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onStatusClick)
                    .semantics { contentDescription = actionLabel },
                contentAlignment = Alignment.Center,
            ) {
                StatusGlyph(
                    status = status,
                    size = 18.dp,
                    modifier = Modifier.graphicsLayer {
                        scaleX = statusScale
                        scaleY = statusScale
                    },
                )
            }
        } else {
            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                StatusGlyph(status, size = 16.dp)
            }
        }
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showProjectIcon) {
                ZkProjectIcon(project = project, size = 12.dp, tint = c.t3)
            }
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ZkText(
                    text = issue.title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = Zk.type.body,
                    color = if (dimmed) c.t3 else c.t1,
                )
                if (showRecurring) {
                    ZkIcon(ZkIcons.Repeat, tint = c.t3, size = 13.dp, contentDescription = "Recurring")
                }
            }
            if (parentTitle != null) {
                ZkText(
                    text = "› $parentTitle",
                    modifier = Modifier.widthIn(max = 220.dp),
                    style = Zk.type.caption,
                    color = c.t4,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (dueLabel != null) {
                ZkText(
                    text = dueLabel,
                    style = Zk.type.secondary.copy(
                        fontWeight = if (dueOverdue) FontWeight.Medium else FontWeight.Normal,
                        fontFeatureSettings = TABULAR,
                    ),
                    color = if (dueOverdue) c.t1 else if (dimmed) c.t4 else c.t3,
                )
            }
            if (isPaused) {
                PausedMark(compact = true)
            }
            ActivityMark(issue, nowMs, compact = true)
            if (waiting != null) {
                WaitingMark(waiting, view.members[waiting.who]?.short, compact = true)
            }
            if (subProgress != null) {
                SubProgressMark(subProgress, compact = true)
            }
            if (isBlocked) {
                ZkIcon(ZkIcons.Ban, tint = c.t3, size = 14.dp, contentDescription = "Blocked")
            }
            if (showAssignee) {
                IssueAvatarWithClaim(
                    member = assignee,
                    hasActiveClaim = hasActiveClaim,
                    size = 22.dp,
                )
            }
        }
    }
}

private class RowCoordHolder(var coords: LayoutCoordinates? = null)
