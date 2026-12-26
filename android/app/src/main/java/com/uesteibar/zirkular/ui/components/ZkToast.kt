package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where a message is on its way out. Only [Shown] counts, is said aloud and takes a press. */
enum class ZkToastPhase {
    Shown,

    /** Fading, with its place still held. */
    Leaving,

    /** It left under a finger: its place stays empty until the finger lifts, so that nothing moves. */
    Gone,

    /** Its place is closing, and the messages above come down. */
    Collapsing,
}

/** Why no message leaves on its time now. */
enum class ZkToastHold { Touch, Focus }

/** A transient bottom toast message with an optional leading icon and Undo action. */
data class ZkToastData(
    val id: Long,
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val icon: ImageVector? = null,
    /** Names what the message is about: a newer one with the same key takes its place. */
    val key: String? = null,
    /** The wall clock time at which it goes, held or not, and from which its action does nothing. */
    val until: Long? = null,
    val phase: ZkToastPhase = ZkToastPhase.Shown,
) {
    val durationMs: Long get() = if (actionLabel != null) TOAST_ACTION_MS else TOAST_PLAIN_MS
}

/**
 * The messages on screen, oldest first, and their clocks, which run on [clock]. A message with an action keeps its
 * full time whatever comes after it.
 */
@Stable
class ZkToastState(private val clock: CoroutineScope, internal val now: () -> Long = System::currentTimeMillis) {
    /** The bars the stack stays above, see [toastsStayAbove]. */
    internal val floors = ZkToastFloors()
    private var nextId = 0L
    private val timers = mutableMapOf<Long, Job>()
    private val deadlines = mutableMapOf<Long, Job>()
    private val holds = mutableSetOf<ZkToastHold>()
    private val announced = mutableSetOf<Long>()
    private val unpressed = mutableMapOf<Long, () -> Unit>()
    internal var overlayHosts by mutableIntStateOf(0)
    var toasts: List<ZkToastData> by mutableStateOf(emptyList())
        private set

    private val shown get() = toasts.filter { it.phase == ZkToastPhase.Shown }

    /**
     * Says [message], and returns what takes it away again, for a change that failed. [onGone] runs when it goes,
     * however it goes, unless its action was taken.
     */
    fun show(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        icon: ImageVector? = null,
        key: String? = null,
        onGone: (() -> Unit)? = null,
        until: Long? = null,
    ): () -> Unit {
        // The same thing said again, or a newer word on the same thing, takes the place of the one on screen.
        val same = shown.firstOrNull {
            if (key != null) it.key == key else actionLabel == null && it.actionLabel == null && it.message == message
        }
        val toast = ZkToastData(same?.id ?: ++nextId, message, actionLabel, onAction, icon, key, until)
        toasts = if (same != null) toasts.map { if (it.id == same.id) toast else it } else toasts + toast
        // Renewed: the one before it is gone, and never pressed.
        if (same != null) end(same.id)
        if (onGone != null) unpressed[toast.id] = onGone
        startClock(toast)
        deadlines.remove(toast.id)?.cancel()
        if (until != null) {
            deadlines[toast.id] = clock.launch {
                delay(until - now())
                dismiss(toast.id)
            }
        }
        if (same == null) makeRoom(toast.id)
        return { dismiss(toast.id) }
    }

    fun showUndo(message: String, key: String? = null, until: Long? = null, onUndo: () -> Unit): () -> Unit =
        show(message, actionLabel = "Undo", onAction = onUndo, key = key, until = until)

    /** Takes the action of the one with [id]: it goes, and is not gone without it. */
    fun press(id: Long) {
        val toast = shown.firstOrNull { it.id == id } ?: return
        // A timer stands still while the phone sleeps, so the press asks the clock too.
        if (toast.until != null && now() >= toast.until) return dismiss(id)
        unpressed.remove(id)
        dismiss(id)
        toast.onAction?.invoke()
    }

    fun dismiss(id: Long) {
        if (toasts.none { it.id == id && it.phase == ZkToastPhase.Shown }) return
        timers.remove(id)?.cancel()
        deadlines.remove(id)?.cancel()
        move(id, ZkToastPhase.Leaving)
        end(id)
        clock.launch {
            delay(TOAST_MOVE_MS)
            if (ZkToastHold.Touch in holds) move(id, ZkToastPhase.Gone) else collapse(id)
        }
    }

    fun dismissKey(key: String) = toasts.filter { it.key == key }.forEach { dismiss(it.id) }

    /** While anything holds the messages, none leaves on its time. When the last hold ends each gets its full time. */
    fun hold(by: ZkToastHold, on: Boolean) {
        if (on) {
            if (!holds.add(by)) return
            timers.values.forEach { it.cancel() }
            timers.clear()
            return
        }
        if (!holds.remove(by)) return
        if (by == ZkToastHold.Touch) toasts.filter { it.phase == ZkToastPhase.Gone }.forEach { collapse(it.id) }
        shown.forEach(::startClock)
    }

    /** True while the one with [id] is on its way down, when a press could land on the wrong button. */
    internal fun moving(id: Long): Boolean =
        toasts.takeWhile { it.id != id }.any { it.phase == ZkToastPhase.Collapsing }

    /** True the first time only: a message that moves to another host is not said aloud again. */
    internal fun firstShowing(id: Long): Boolean = announced.add(id)

    /** Says that the one with [id] went without its action: once, and never after a press. */
    private fun end(id: Long) {
        unpressed.remove(id)?.invoke()
    }

    private fun startClock(toast: ZkToastData) {
        timers.remove(toast.id)?.cancel()
        if (holds.isNotEmpty()) return
        timers[toast.id] = clock.launch {
            delay(toast.durationMs)
            dismiss(toast.id)
        }
    }

    private fun move(id: Long, phase: ZkToastPhase) {
        toasts = toasts.map { if (it.id == id) it.copy(phase = phase) else it }
    }

    private fun collapse(id: Long) {
        move(id, ZkToastPhase.Collapsing)
        clock.launch {
            delay(TOAST_MOVE_MS)
            toasts = toasts.filterNot { it.id == id }
        }
    }

    /**
     * At most three show. The oldest plain one goes first, never the one just said. A message with an action only
     * gives way to a newer one with an action: a plain one shows as a fourth, for its short time.
     */
    private fun makeRoom(newest: Long) {
        while (shown.size > TOAST_MAX_SHOWN) {
            val actions = shown.filter { it.actionLabel != null }
            val out = shown.firstOrNull { it.actionLabel == null && it.id != newest }
                ?: actions.firstOrNull().takeIf { actions.size > TOAST_MAX_SHOWN }
                ?: return
            dismiss(out.id)
        }
    }
}

@Composable
fun rememberZkToastState(): ZkToastState {
    val clock = rememberCoroutineScope()
    return remember { ZkToastState(clock) }
}

/**
 * Floating monochrome toast pills stacked near the bottom of the screen, the oldest at the foot.
 * Pass [isOverlay] = true when hosted inside a modal dialog window so the base host behind the
 * scrim hides itself and only one stack renders at a time.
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

    var foot by remember { mutableFloatStateOf(0f) }
    val gap = with(LocalDensity.current) { TOAST_BAR_GAP.toPx() }

    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomPadding)
            .onGloballyPositioned { foot = it.positionInWindow().y + it.size.height },
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (isOverlay || state.overlayHosts == 0) {
            DisposableEffect(state) { onDispose { state.hold(ZkToastHold.Focus, false) } }
            Column(
                // A comment box or a bar of actions can reach the foot, above all with the keyboard up.
                Modifier.offset {
                    val lift = if (isOverlay) 0f else toastLift(foot, state.floors.tops.values, gap)
                    IntOffset(0, -lift.roundToInt())
                }.onFocusChanged { state.hold(ZkToastHold.Focus, it.hasFocus) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                state.toasts.asReversed().forEach { data -> key(data.id) { ZkToastItem(state, data) } }
            }
        }
    }
}

@Composable
private fun ZkToastItem(state: ZkToastState, data: ZkToastData) {
    val fresh = remember { state.firstShowing(data.id) }
    val place = remember { MutableTransitionState(!fresh) }
    place.targetState = data.phase != ZkToastPhase.Collapsing
    val visibility by animateFloatAsState(
        if (data.phase == ZkToastPhase.Shown) 1f else 0f,
        tween(TOAST_MOVE_MS.toInt()),
        label = "toast",
    )
    AnimatedVisibility(
        visibleState = place,
        enter = fadeIn() + slideInVertically { it / 2 },
        // The gap is inside, so it closes with the message and the ones above come down in one move.
        exit = shrinkVertically(tween(TOAST_MOVE_MS.toInt()), clip = false),
    ) {
        Box(
            Modifier
                .padding(top = TOAST_GAP)
                .graphicsLayer {
                    alpha = visibility
                    translationY = (1f - visibility) * size.height / 2
                },
        ) {
            ZkToastPill(
                data = data,
                announce = fresh,
                pressable = { data.phase == ZkToastPhase.Shown && !state.moving(data.id) },
                onAction = { state.press(data.id) },
                onDismiss = { state.dismiss(data.id) },
                onTouchChange = { down -> state.hold(ZkToastHold.Touch, down) },
            )
        }
    }
}

@Composable
private fun ZkToastPill(
    data: ZkToastData,
    announce: Boolean,
    pressable: () -> Boolean,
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
            .then(
                // One that has left is not there for a screen reader, though its place may be.
                if (data.phase != ZkToastPhase.Shown) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier.semantics {
                        if (announce) liveRegion = LiveRegionMode.Polite
                        customActions = listOf(
                            CustomAccessibilityAction("Dismiss") {
                                onDismiss()
                                true
                            },
                        )
                    }
                },
            )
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
                    .clickable(enabled = pressable(), role = Role.Button, onClick = onAction)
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

private const val TOAST_PLAIN_MS = 2_600L
private const val TOAST_ACTION_MS = 5_000L

/** One fade, and one move of the messages above. */
internal const val TOAST_MOVE_MS = 220L
private val TOAST_BAR_GAP = 8.dp
private const val TOAST_MAX_SHOWN = 3
private val TOAST_GAP = 8.dp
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
