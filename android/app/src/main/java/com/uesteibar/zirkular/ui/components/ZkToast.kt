package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** A transient bottom toast message with an optional leading icon and Undo action. */
data class ZkToastData(
    val id: Long,
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val icon: ImageVector? = null,
    /** Runs when the toast goes and its action was not taken. */
    val onGone: (() -> Unit)? = null,
    val durationMs: Long = if (actionLabel != null) 5_000L else 2_600L,
)

@Stable
class ZkToastState {
    private var nextId by mutableLongStateOf(0L)
    internal var overlayHosts by mutableIntStateOf(0)
    var current: ZkToastData? by mutableStateOf(null)
        private set

    fun show(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        icon: ImageVector? = null,
        onGone: (() -> Unit)? = null,
    ) {
        nextId++
        val before = current
        current = ZkToastData(
            id = nextId,
            message = message,
            actionLabel = actionLabel,
            onAction = onAction,
            icon = icon,
            onGone = onGone,
        )
        before?.onGone?.invoke()
    }

    fun showUndo(message: String, onUndo: () -> Unit) = show(message, actionLabel = "Undo", onAction = onUndo)

    fun dismiss() {
        val before = current
        current = null
        before?.onGone?.invoke()
    }

    /** The action was taken: the toast goes, and is not gone without it. */
    fun act() {
        val before = current
        current = null
        before?.onAction?.invoke()
    }
}

@Composable
fun rememberZkToastState(): ZkToastState = remember { ZkToastState() }

/**
 * Floating monochrome toast pill centered near the bottom of the screen.
 * Automatically dismisses after [ZkToastData.durationMs].
 * Pass [isOverlay] = true when hosted inside a modal dialog window so the base host behind the
 * scrim hides itself and only one toast renders at a time.
 */
@Composable
fun ZkToastHost(
    state: ZkToastState,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = ZkDimens.pill + ZkDimens.pillLift + 16.dp,
    isOverlay: Boolean = false,
) {
    if (isOverlay) {
        DisposableEffect(state) {
            state.overlayHosts++
            onDispose { state.overlayHosts = (state.overlayHosts - 1).coerceAtLeast(0) }
        }
    }

    val active = state.current
    var shown by remember { mutableStateOf(active) }
    if (active != null) shown = active
    var touchedId by remember { mutableStateOf<Long?>(null) }
    val held = active != null && touchedId == active.id

    LaunchedEffect(active?.id, held) {
        if (active == null || held) return@LaunchedEffect
        delay(active.durationMs)
        if (state.current?.id == active.id) state.dismiss()
    }

    val shouldShow = active != null && (isOverlay || state.overlayHosts == 0)

    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = shouldShow,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            shown?.let { data ->
                ZkToastPill(
                    data = data,
                    onAction = state::act,
                    onDismiss = { state.dismiss() },
                    onTouchChange = { down ->
                        touchedId = if (down) data.id else touchedId.takeUnless { it == data.id }
                    },
                )
            }
        }
    }
}

@Composable
private fun ZkToastPill(
    data: ZkToastData,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    onTouchChange: (Boolean) -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(22.dp)
    val scope = rememberCoroutineScope()
    val offset = remember(data.id) { Animatable(0f) }
    var widthPx by remember(data.id) { mutableIntStateOf(0) }
    Row(
        Modifier
            .widthIn(max = 360.dp)
            .heightIn(min = 44.dp)
            .onSizeChanged { widthPx = it.width }
            .graphicsLayer {
                translationX = offset.value
                alpha = (1f - abs(offset.value) / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
            .shadow(12.dp, shape, ambientColor = c.shadow, spotColor = c.shadow)
            .clip(shape)
            .background(c.ink)
            .draggable(
                state = rememberDraggableState { delta ->
                    scope.launch { offset.snapTo(offset.value + delta) }
                },
                orientation = Orientation.Horizontal,
                onDragStopped = { velocity ->
                    val width = widthPx.toFloat()
                    if (toastSwipeDismisses(offset.value, width, velocity)) {
                        offset.animateTo(toastSwipeDirection(offset.value, velocity) * width, tween(140))
                        onDismiss()
                    } else {
                        offset.animateTo(0f, spring(stiffness = 600f))
                    }
                },
            )
            .pointerInput(data.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onTouchChange(true)
                    try {
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                    } finally {
                        onTouchChange(false)
                    }
                }
            }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                customActions = listOf(
                    CustomAccessibilityAction("Dismiss") {
                        onDismiss()
                        true
                    },
                )
            }
            .padding(
                start = 18.dp,
                end = if (data.actionLabel != null) 6.dp else 18.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (data.icon != null) {
            ZkIcon(data.icon, tint = c.onInk, size = 16.dp)
            Spacer(Modifier.width(8.dp))
        }
        ZkText(
            text = data.message,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 4.dp),
            style = Zk.type.secondary.copy(fontSize = Zk.type.label.fontSize),
            color = c.onInk,
            maxLines = 3,
        )
        if (data.actionLabel != null && data.onAction != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                ZkText(
                    text = data.actionLabel,
                    style = Zk.type.secondary.copy(
                        fontSize = Zk.type.label.fontSize,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = c.onInk,
                )
            }
        }
    }
}

private const val TOAST_FLING_VELOCITY = 1_000f

/** True when releasing a dragged toast at [offsetPx] with [velocityPx] should dismiss it. */
internal fun toastSwipeDismisses(offsetPx: Float, widthPx: Float, velocityPx: Float): Boolean =
    abs(velocityPx) >= TOAST_FLING_VELOCITY ||
        (widthPx > 0f && abs(offsetPx) >= widthPx / 3f)

/** Which way the toast slides out: its fling direction, else the side it was dragged to. */
internal fun toastSwipeDirection(offsetPx: Float, velocityPx: Float): Float = when {
    abs(velocityPx) >= TOAST_FLING_VELOCITY -> if (velocityPx >= 0f) 1f else -1f
    offsetPx < 0f -> -1f
    else -> 1f
}
