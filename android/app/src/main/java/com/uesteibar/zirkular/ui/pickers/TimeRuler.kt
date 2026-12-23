package com.uesteibar.zirkular.ui.pickers

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.LAST_STEP
import com.uesteibar.zirkular.replica.Motion
import com.uesteibar.zirkular.replica.STEPS
import com.uesteibar.zirkular.replica.STEPS_PER_HOUR
import com.uesteibar.zirkular.replica.STEP_MIN
import com.uesteibar.zirkular.replica.fling
import com.uesteibar.zirkular.replica.glide
import com.uesteibar.zirkular.replica.laterBy
import com.uesteibar.zirkular.replica.stepAt
import com.uesteibar.zirkular.replica.stepOf
import com.uesteibar.zirkular.ui.theme.TABULAR
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The room between two ticks. */
private val STEP_WIDTH = 13.dp
private val RULER_HEIGHT = 70.dp
private val TICK_TOP = 8.dp
private val TICK_WIDTH = 1.5.dp
private val TICK_HEIGHT = 12.dp
private val HOUR_HEIGHT = 22.dp
private val HOUR_LABEL_TOP = 36.dp
private val PIN_TOP = 3.dp
private val PIN_WIDTH = 2.5.dp
private val PIN_HEIGHT = 33.dp

/** Between the outline and the faint text: a quarter of an hour, next to an hour. */
private const val TICK_TONE = 0.45f

/** The ends of the ruler fade into the card. */
private val FADE = arrayOf(0.05f to Color.Transparent, 0.3f to Color.Black, 0.7f to Color.Black, 0.95f to Color.Transparent)

/** What is left of a tick the ruler cannot go to. */
private const val PAST_TONE = 0.25f

private const val FOLD_MS = 300
private const val FOLD_FADE_MS = 200

/** Moved less than this, a press is a tap: the ruler goes to that place. */
private val TAP_SLOP = 4.dp
/** A hand that waited this long before letting go throws nothing. */
private const val STILL_MS = 90L
/** The speed of the hand is smoothed over its last moves; two events closer than this count as this far apart. */
private const val NEW_SPEED = 0.6f
private const val MIN_FRAME_MS = 8L
/** Farther than this from its place, in steps, a ruler is seen to move. */
private const val MOVING_STEPS = 0.5f

private const val HOURS = STEPS / STEPS_PER_HOUR
private const val NANOS_PER_MS = 1_000_000f
private const val RULER_LABEL = "Time of day"

/** Whether the person turned animations off for the whole device. */
internal val CoroutineScope.motionOff: Boolean get() = coroutineContext[MotionDurationScale]?.scaleFactor == 0f

/**
 * Where the ruler is and where it goes (web/src/ui/TimeRuler.tsx). It follows the hand one to one, coasts when thrown,
 * and rests on a step. [onTime] hears each new time under the pin.
 */
@Stable
class RulerState(time: String, private val scope: CoroutineScope, private val onTime: (String) -> Unit) {
    /** In steps from midnight. Read it while drawing: it changes on every frame of a throw. */
    var place by mutableFloatStateOf(stepOf(time))
        private set
    /** The last step it can be sent to. The ticks after it are dim. */
    var last by mutableIntStateOf(LAST_STEP)

    private var goal: Float? = null
    private var running: Job? = null

    /** The time this ruler told last: when it comes back there is nothing to follow. */
    private var told = time

    val moving: Boolean get() = goal?.let { abs(it - place) >= MOVING_STEPS } ?: false

    fun halt() {
        running?.cancel()
        goal = null
    }

    fun dragBy(steps: Float) {
        place = (place + steps).coerceIn(0f, last.toFloat())
        say(stepAt(place))
    }

    /** Let go at a [speed] in steps per ms. */
    fun letGo(speed: Float) = run(fling(place, if (scope.motionOff) 0f else speed, last)) { say(stepAt(place)) }

    /** Sent by hand to a step this far away: the time is known at once, the ruler follows. */
    fun sendBy(steps: Float) {
        if (abs(steps) < MOVING_STEPS) return
        val step = (place + steps).roundToInt().coerceIn(0, last)
        run(glide(place, step.toFloat()))
        say(stepAt(step.toFloat()))
    }

    /** A time set elsewhere: the ruler goes there, and is just there while nobody sees it. */
    fun follow(time: String, seen: Boolean) {
        if (time == told) return
        told = time
        if (seen) return run(glide(place, stepOf(time)))
        halt()
        place = stepOf(time)
    }

    private fun say(time: String) {
        if (time == told) return
        told = time
        onTime(time)
    }

    private fun run(motion: Motion, onPlace: () -> Unit = {}) {
        halt()
        goal = motion(Float.POSITIVE_INFINITY).place
        running = scope.launch {
            var since: Long? = null
            var resting = false
            while (!resting) {
                withFrameNanos { now ->
                    val start = since ?: now.also { since = it }
                    val spot = motion(if (scope.motionOff) Float.POSITIVE_INFINITY else (now - start) / NANOS_PER_MS)
                    place = spot.place
                    onPlace()
                    resting = spot.resting
                }
            }
            goal = null
        }
    }
}

/**
 * The day as a ruler with a tick each quarter of an hour, under a fixed pin. While not [open] it has no height and takes
 * no touch. Its place is only read while drawing, so a throw recomposes nothing but what shows the time.
 */
@Composable
fun TimeRuler(time: String, open: Boolean, onTime: (String) -> Unit, modifier: Modifier = Modifier, last: Int = LAST_STEP) {
    val c = Zk.colors
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val tell by rememberUpdatedState(onTime)
    val state = remember {
        RulerState(time, scope) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            tell(it)
        }
    }
    val height = remember { Animatable(if (open) 1f else 0f) }
    val shown = remember { Animatable(if (open) 1f else 0f) }
    // Not in an effect with a coroutine: by the time that runs, the ruler may have told a later time.
    SideEffect {
        state.last = last
        state.follow(time, seen = height.value > 0f)
    }
    LaunchedEffect(open) {
        val to = if (open) 1f else 0f
        if (!open) state.halt()
        launch { height.animateTo(to, tween(FOLD_MS, easing = PICKER_EASE)) }
        shown.animateTo(to, tween(FOLD_FADE_MS))
    }

    val measurer = rememberTextMeasurer(cacheSize = HOURS)
    val labelStyle = Zk.type.secondary.copy(fontFeatureSettings = TABULAR)
    val labels = remember(measurer, labelStyle) { List(HOURS) { measurer.measure(it.toString().padStart(2, '0'), labelStyle) } }
    val tick = lerp(c.line2, c.t4, TICK_TONE)

    Spacer(
        modifier
            .fillMaxWidth()
            .clipToBounds()
            .layout { measurable, constraints ->
                val ruler = measurable.measure(constraints)
                layout(ruler.width, (ruler.height * height.value).roundToInt()) { ruler.place(0, 0) }
            }
            .height(RULER_HEIGHT)
            // Its ends are at the edges of the screen, where a swipe would go back.
            .then(if (open) Modifier.systemGestureExclusion() else Modifier)
            .pointerInput(open) { if (open) dragRuler(state) }
            .clearAndSetSemantics {
                if (!open) return@clearAndSetSemantics
                contentDescription = RULER_LABEL
                stateDescription = time
                val at = stepOf(time).coerceAtMost(last.toFloat())
                progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
                setProgress { to ->
                    val end = to.coerceAtMost(last.toFloat())
                    val by = (end - at).roundToInt()
                    tell(if (abs(by) == 1) laterBy(time, by * STEP_MIN) else stepAt(end))
                    true
                }
            }
            .graphicsLayer {
                alpha = shown.value
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawBehind {
                drawTicks(state.place, state.last, tick, c.t3, labels)
                drawBar(size.width / 2, PIN_TOP, PIN_WIDTH, PIN_HEIGHT, c.ink)
                drawRect(Brush.horizontalGradient(*FADE), blendMode = BlendMode.DstIn)
            },
    )
}

private fun DrawScope.drawTicks(place: Float, last: Int, tick: Color, hour: Color, labels: List<TextLayoutResult>) {
    val step = STEP_WIDTH.toPx()
    val pin = size.width / 2
    val reach = pin / step
    for (i in floor(place - reach).toInt().coerceAtLeast(0)..ceil(place + reach).toInt().coerceAtMost(STEPS)) {
        val x = pin + (i - place) * step
        // Midnight at the end of a whole day is not past it.
        val shade = if (i > last && last < LAST_STEP) PAST_TONE else 1f
        if (i % STEPS_PER_HOUR != 0) {
            drawBar(x, TICK_TOP, TICK_WIDTH, TICK_HEIGHT, tick.copy(alpha = tick.alpha * shade))
            continue
        }
        val ink = hour.copy(alpha = hour.alpha * shade)
        drawBar(x, TICK_TOP, TICK_WIDTH, HOUR_HEIGHT, ink)
        val label = labels[i / STEPS_PER_HOUR % HOURS]
        drawText(label, ink, Offset(x - label.size.width / 2f, HOUR_LABEL_TOP.toPx()))
    }
}

/** An upright bar with round ends, [x] in its middle. */
private fun DrawScope.drawBar(x: Float, top: Dp, width: Dp, height: Dp, color: Color) =
    drawRoundRect(color, Offset(x - width.toPx() / 2, top.toPx()), Size(width.toPx(), height.toPx()), CornerRadius(width.toPx() / 2))

private suspend fun PointerInputScope.dragRuler(state: RulerState) = awaitEachGesture {
    val step = STEP_WIDTH.toPx()
    val down = awaitFirstDown()
    down.consume()
    val caught = state.moving
    state.halt()
    var x = down.position.x
    var at = down.uptimeMillis
    var speed = 0f
    var moved = false
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) {
            // The system took the touch away: it comes consumed.
            val canceled = change.isConsumed
            change.consume()
            when {
                moved -> state.letGo(if (change.uptimeMillis - at > STILL_MS) 0f else speed)
                // A press that stops a moving ruler only stops it.
                caught || canceled -> state.letGo(0f)
                else -> state.sendBy((change.position.x - size.width / 2f) / step)
            }
            return@awaitEachGesture
        }
        if (!moved && abs(change.position.x - down.position.x) < TAP_SLOP.toPx()) continue
        val by = -(change.position.x - x) / step
        speed = speed * (1 - NEW_SPEED) + by / (change.uptimeMillis - at).coerceAtLeast(MIN_FRAME_MS) * NEW_SPEED
        moved = true
        x = change.position.x
        at = change.uptimeMillis
        change.consume()
        state.dragBy(by)
    }
    state.letGo(0f)
}
