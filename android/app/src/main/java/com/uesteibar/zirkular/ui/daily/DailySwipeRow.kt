package com.uesteibar.zirkular.ui.daily

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.IssueMarksIndex
import com.uesteibar.zirkular.ui.lists.IssueRowItem
import com.uesteibar.zirkular.ui.lists.isClosedStatus
import com.uesteibar.zirkular.ui.lists.issueStatusOf
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch
import kotlin.math.abs

private val SWIPE_MAX_OFFSET = 140.dp
private val SWIPE_TRIGGER = 70.dp
private const val SWIPE_VELOCITY_TRIGGER = 900f
private val LIGHT_DATE_BG = Color(0xFF71717A)
private val DARK_DATE_BG = Color(0xFF3F3F46)

/**
 * A Daily issue row keeping [IssueRowItem] anatomy with monochrome swipe gestures:
 * - Swipe right: mark done (or reopen if already Done), revealing ink fill + check icon.
 * - Swipe left: open the due-date sheet, revealing mid-grey fill + calendar icon.
 * - Accessibility custom actions ("Mark done" / "Mark not done" and "Change due date").
 * - Status circle tap fills + pops + folds smoothly away.
 */
@Composable
fun DailySwipeRow(
    issue: Issue,
    view: Replica,
    marks: IssueMarksIndex,
    nowMs: Long,
    showProjectIcon: Boolean,
    dueLabel: String?,
    dueOverdue: Boolean,
    dimmed: Boolean,
    highlighted: Boolean,
    completingTarget: String?,
    folding: Boolean,
    showAssignee: Boolean = true,
    onClick: () -> Unit,
    onLongPress: ((CtxMenuAnchor) -> Unit)?,
    onToggleDone: () -> Unit,
    onOpenDateSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val maxOffsetPx = with(density) { SWIPE_MAX_OFFSET.toPx() }
    val triggerPx = with(density) { SWIPE_TRIGGER.toPx() }
    val offset = remember(issue.key) { Animatable(0f) }
    var crossedTrigger by remember(issue.key) { mutableStateOf(false) }

    // Pop animation on the status circle when marking done/undone.
    val circleScale = remember(issue.key) { Animatable(1f) }
    LaunchedEffect(completingTarget) {
        if (completingTarget != null) {
            circleScale.snapTo(1f)
            circleScale.animateTo(0.72f, tween(110, easing = DAILY_EASE))
            circleScale.animateTo(1f, tween(150, easing = DAILY_EASE))
        } else {
            circleScale.snapTo(1f)
        }
    }

    val isDone = isClosedStatus(issue.status)
    val statusOverride: IssueStatus? = completingTarget?.let(::issueStatusOf)

    AnimatedVisibility(
        visible = !folding,
        exit = shrinkVertically(tween(210, easing = DAILY_EASE)) + fadeOut(tween(170)),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clipToBounds()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(if (isDone) "Mark not done" else "Mark done") {
                            onToggleDone()
                            true
                        },
                        CustomAccessibilityAction("Change due date") {
                            onOpenDateSheet()
                            true
                        },
                    )
                },
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = if (offset.value > 0.5f) 1f else 0f }
                    .background(c.ink)
                    .padding(start = 22.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                ZkIcon(ZkIcons.Check, tint = c.onInk, size = 20.dp)
            }
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = if (offset.value < -0.5f) 1f else 0f }
                    .background(if (c.isDark) DARK_DATE_BG else LIGHT_DATE_BG)
                    .padding(end = 22.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                ZkIcon(ZkIcons.Calendar, tint = Color.White, size = 20.dp)
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer { translationX = offset.value }
                    .background(c.bg)
                    .draggable(
                        orientation = Orientation.Horizontal,
                        state = rememberDraggableState { delta ->
                            val next = (offset.value + delta).coerceIn(-maxOffsetPx, maxOffsetPx)
                            val nowCrossed = abs(next) >= triggerPx
                            if (nowCrossed && !crossedTrigger) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            crossedTrigger = nowCrossed
                            scope.launch { offset.snapTo(next) }
                        },
                        onDragStopped = { velocity ->
                            val current = offset.value
                            crossedTrigger = false
                            val swipeRight = current > triggerPx || (current > triggerPx * 0.5f && velocity > SWIPE_VELOCITY_TRIGGER)
                            val swipeLeft = current < -triggerPx || (current < -triggerPx * 0.5f && velocity < -SWIPE_VELOCITY_TRIGGER)
                            scope.launch {
                                offset.animateTo(0f, spring(stiffness = 650f))
                            }
                            when {
                                swipeRight -> onToggleDone()
                                swipeLeft -> onOpenDateSheet()
                            }
                        },
                    ),
            ) {
                IssueRowItem(
                    issue = issue,
                    view = view,
                    marks = marks,
                    nowMs = nowMs,
                    showProjectIcon = showProjectIcon,
                    onClick = onClick,
                    highlighted = highlighted,
                    onLongPress = onLongPress,
                    onStatusClick = onToggleDone,
                    statusOverride = statusOverride,
                    statusScale = circleScale.value,
                    dueLabel = dueLabel,
                    dueOverdue = dueOverdue,
                    dimmed = dimmed,
                    showRecurring = issue.recurrenceId != null,
                    showAssignee = showAssignee,
                )
            }
        }
    }
}
