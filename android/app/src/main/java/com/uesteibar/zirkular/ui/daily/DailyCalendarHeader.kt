package com.uesteibar.zirkular.ui.daily

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

internal val DAILY_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val ROW_HEIGHT = 56.dp

// A day is a glass: taller in the week strip, square in the month; sizes ease between the two as the month opens.
private val STRIP_GLASS_WIDTH = 40.dp
private val STRIP_GLASS_HEIGHT = 46.dp
private val STRIP_GLASS_CORNER = 10.dp
private val MONTH_GLASS_SIZE = 36.dp
private val MONTH_GLASS_CORNER = 9.dp
private val GLASS_EDGE = 1.dp
private val SELECTION_OUTLINE = 1.5.dp
private val WEEKDAY_LETTERS = listOf("M", "T", "W", "T", "F", "S", "S")
private const val PUCK_SLIDE_MS = 260
private const val GLASS_LEVEL_MS = 700
private const val EXPAND_MS = 300
private const val MONTH_FOLD_DELAY_MS = 170L
private const val WEEK_SLIDE_MS = 240

/**
 * Variant D ("Week that opens into the month"):
 * - Date bar: selected day label + long date (or Month Year when open), Today pill when away, prev/next arrows.
 * - 7-day Monday-first week strip of day glasses filled by their open work, a sliding selection outline (~260ms)
 *   and a today ring.
 * - Horizontal swipe changes week (or month when open); vertical drag or tap on the grabber expands/folds the month.
 */
@Composable
fun DailyCalendarHeader(
    selectedDay: LocalDate,
    today: LocalDate,
    openWork: Map<String, Int>,
    onSelectDay: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onShownWeekChange: (LocalDate) -> Unit = {},
) {
    val c = Zk.colors
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var displayedWeek by remember { mutableStateOf(mondayOf(selectedDay)) }
    var calOpen by remember { mutableStateOf(false) }
    var foldRowOverride by remember { mutableStateOf<Int?>(null) }
    var gridWidthPx by remember { mutableIntStateOf(0) }

    val grid = remember(displayedWeek) { monthGridForWeek(displayedWeek) }
    LaunchedEffect(displayedWeek) { onShownWeekChange(displayedWeek) }
    val rowHeightPx = with(density) { ROW_HEIGHT.toPx() }
    val puckWidthPx = with(density) { STRIP_GLASS_WIDTH.toPx() }
    val puckHeightPx = with(density) { STRIP_GLASS_HEIGHT.toPx() }
    val swipeThresholdPx = with(density) { 48.dp.toPx() }
    val slideOffsetPx = with(density) { 36.dp.toPx() }

    val expandProgress = remember { Animatable(0f) }
    val swipeX = remember { Animatable(0f) }

    // Puck cell coordinates inside the current grid.
    val initialIdx = grid.indexOf(selectedDay)
    val puckCol = remember { Animatable(if (initialIdx >= 0) (initialIdx % 7).toFloat() else 0f) }
    val puckRow = remember { Animatable(if (initialIdx >= 0) (initialIdx / 7).toFloat() else 0f) }
    val puckAlpha = remember { Animatable(if (initialIdx >= 0) 1f else 0f) }
    var lastGridMonth by remember { mutableStateOf(grid.yearMonth) }

    // Animate the sliding puck whenever selectedDay or the displayed month grid changes.
    LaunchedEffect(selectedDay, grid.startMonday, grid.rows) {
        val idx = grid.indexOf(selectedDay)
        val sameMonth = grid.yearMonth == lastGridMonth
        lastGridMonth = grid.yearMonth
        if (idx < 0) {
            puckAlpha.animateTo(0f, tween(120))
        } else {
            val targetCol = (idx % 7).toFloat()
            val targetRow = (idx / 7).toFloat()
            if (!sameMonth || puckAlpha.value < 0.5f) {
                puckCol.snapTo(targetCol)
                puckRow.snapTo(targetRow)
                puckAlpha.animateTo(1f, tween(160))
            } else {
                launch { puckCol.animateTo(targetCol, tween(PUCK_SLIDE_MS, easing = DAILY_EASE)) }
                launch { puckRow.animateTo(targetRow, tween(PUCK_SLIDE_MS, easing = DAILY_EASE)) }
                if (puckAlpha.value < 1f) launch { puckAlpha.animateTo(1f, tween(120)) }
            }
        }
    }

    fun setOpen(open: Boolean) {
        calOpen = open
        scope.launch {
            expandProgress.animateTo(
                if (open) 1f else 0f,
                tween(EXPAND_MS, easing = DAILY_EASE),
            )
        }
    }

    fun navigate(delta: Int) {
        val nextWeek = if (calOpen) {
            stepMonthWeek(displayedWeek, delta.toLong())
        } else {
            displayedWeek.plusWeeks(delta.toLong())
        }
        displayedWeek = nextWeek
        scope.launch {
            swipeX.snapTo(delta * slideOffsetPx)
            swipeX.animateTo(0f, tween(WEEK_SLIDE_MS, easing = DAILY_EASE))
        }
    }

    fun jumpToDay(day: LocalDate) {
        val targetWeek = mondayOf(day)
        val wasOpen = calOpen
        onSelectDay(day)
        if (wasOpen) {
            val idxInGrid = grid.indexOf(day)
            val sameMonth = day.year == grid.year && day.monthValue == grid.month
            if (sameMonth) {
                displayedWeek = targetWeek
            } else if (idxInGrid >= 0) {
                foldRowOverride = idxInGrid / 7
            }
            scope.launch {
                delay(MONTH_FOLD_DELAY_MS)
                calOpen = false
                expandProgress.animateTo(0f, tween(EXPAND_MS, easing = DAILY_EASE))
                foldRowOverride = null
                if (!sameMonth) {
                    displayedWeek = targetWeek
                }
            }
        } else if (targetWeek != displayedWeek) {
            val dir = if (targetWeek.isAfter(displayedWeek)) 1 else -1
            displayedWeek = targetWeek
            scope.launch {
                swipeX.snapTo(dir * slideOffsetPx)
                swipeX.animateTo(0f, tween(WEEK_SLIDE_MS, easing = DAILY_EASE))
            }
        }
    }

    // Keep displayedWeek synced if selectedDay changes externally (e.g. midnight rollover).
    LaunchedEffect(selectedDay) {
        if (!calOpen && grid.indexOf(selectedDay) < 0) {
            displayedWeek = mondayOf(selectedDay)
        }
    }

    val activeWeekRow = foldRowOverride ?: grid.weekIndex
    val todayRingColor = if (c.isDark) c.t4 else Color(0xFFB4B4BB)

    Column(
        modifier
            .fillMaxWidth()
            .background(c.bg),
    ) {
        // 1. Header bar: title + long date (or Month Year when open), Today pill, prev/next arrows.
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .padding(start = ZkDimens.page, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (calOpen) {
                ZkText(
                    text = monthHeaderLabel(grid.year, grid.month),
                    style = Zk.type.heading,
                    color = c.t1,
                )
            } else {
                ZkText(
                    text = dailyHeaderTitle(selectedDay, today),
                    style = Zk.type.heading,
                    color = c.t1,
                )
                val subtitle = dailyHeaderSubtitle(selectedDay, today)
                if (subtitle != null) {
                    Spacer(Modifier.width(8.dp))
                    ZkText(
                        text = subtitle,
                        style = Zk.type.secondary,
                        color = c.t3,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (selectedDay != today) {
                Box(
                    Modifier
                        .heightIn(min = 28.dp)
                        .clip(CircleShape)
                        .background(c.surface)
                        .border(1.dp, c.line2, CircleShape)
                        .clickable(role = Role.Button, onClickLabel = "Go to today") { jumpToDay(today) }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ZkText(
                        text = "Today",
                        style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium),
                        color = c.t2,
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            ZkIconButton(
                icon = ZkIcons.ChevronLeft,
                contentDescription = if (calOpen) "Previous month" else "Previous week",
                onClick = { navigate(-1) },
                look = ZkButtonLook.Plain,
                size = 34.dp,
                iconSize = 18.dp,
                tint = c.t2,
            )
            ZkIconButton(
                icon = ZkIcons.ChevronRight,
                contentDescription = if (calOpen) "Next month" else "Next week",
                onClick = { navigate(1) },
                look = ZkButtonLook.Plain,
                size = 34.dp,
                iconSize = 18.dp,
                tint = c.t2,
            )
        }

        // 2. Weekday letters (Monday first).
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 20.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WEEKDAY_LETTERS.forEach { letter ->
                ZkText(
                    text = letter,
                    modifier = Modifier.weight(1f),
                    style = Zk.type.caption,
                    color = c.t3,
                    align = TextAlign.Center,
                )
            }
        }

        // 3. Calendar viewport (1 row when folded, full month rows when open) with horizontal swipe.
        // Animation reads stay in layout/graphicsLayer phases so day cells never recompose per frame.
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .layout { measurable, constraints ->
                    val p = expandProgress.value.coerceIn(0f, 1f)
                    val hPx = (rowHeightPx + (grid.rows - 1) * rowHeightPx * p).roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(constraints.copy(minHeight = hPx, maxHeight = hPx))
                    layout(placeable.width, hPx) {
                        placeable.place(0, 0)
                    }
                }
                .clipToBounds()
                .onSizeChanged { gridWidthPx = it.width }
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        scope.launch { swipeX.snapTo(swipeX.value + delta * 0.6f) }
                    },
                    onDragStopped = { velocity ->
                        val offset = swipeX.value
                        if (abs(offset) > swipeThresholdPx || abs(velocity) > 700f) {
                            val dir = if (offset < 0f || (abs(offset) <= swipeThresholdPx && velocity < 0f)) 1 else -1
                            navigate(dir)
                        } else {
                            scope.launch { swipeX.animateTo(0f, tween(180, easing = DAILY_EASE)) }
                        }
                    },
                ),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top, unbounded = true)
                    .height(ROW_HEIGHT * grid.rows)
                    .graphicsLayer {
                        val p = expandProgress.value.coerceIn(0f, 1f)
                        val sx = swipeX.value
                        translationY = -activeWeekRow * rowHeightPx * (1f - p)
                        translationX = sx
                        alpha = (1f - (abs(sx) / (gridWidthPx.coerceAtLeast(1) * 0.85f))).coerceIn(0.4f, 1f)
                    },
            ) {
                MonthDayCells(
                    grid = grid,
                    selectedDay = selectedDay,
                    today = today,
                    openWork = openWork,
                    monthOpen = calOpen,
                    expand = { expandProgress.value.coerceIn(0f, 1f) },
                    todayRingColor = todayRingColor,
                    onPickDay = ::jumpToDay,
                )

                // Sliding selection outline drawn over the glasses (pure graphicsLayer transform and draw).
                Box(
                    Modifier
                        .size(STRIP_GLASS_WIDTH, STRIP_GLASS_HEIGHT)
                        .graphicsLayer {
                            val w = gridWidthPx
                            val a = puckAlpha.value
                            if (w <= 0 || a <= 0.01f) {
                                alpha = 0f
                            } else {
                                val cellW = w / 7f
                                translationX = puckCol.value * cellW + (cellW - puckWidthPx) / 2f
                                translationY = puckRow.value * rowHeightPx + (rowHeightPx - puckHeightPx) / 2f
                                alpha = a
                            }
                        }
                        .drawBehind {
                            val p = expandProgress.value.coerceIn(0f, 1f)
                            drawGlassEdge(glassBounds(p), glassCorner(p), SELECTION_OUTLINE.toPx(), c.ink)
                        },
                )
            }
        }

        // 4. Grabber handle: tap or drag down to open the month, drag up to fold to the week.
        val maxExpandPx = ((grid.rows - 1).coerceAtLeast(1)) * rowHeightPx
        val grabLabel = if (calOpen) "Fold to the week" else "Open the month"
        Box(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .clickable(role = Role.Button, onClickLabel = grabLabel) { setOpen(!calOpen) }
                .pointerInput(grid.rows, calOpen) {
                    var totalDy = 0f
                    detectVerticalDragGestures(
                        onDragStart = { totalDy = 0f },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            totalDy += dragAmount
                            val next = (expandProgress.value + dragAmount / maxExpandPx).coerceIn(0f, 1f)
                            scope.launch { expandProgress.snapTo(next) }
                        },
                        onDragEnd = {
                            val shouldOpen = when {
                                totalDy > 24.dp.toPx() -> true
                                totalDy < -24.dp.toPx() -> false
                                !calOpen -> expandProgress.value > 0.25f
                                else -> expandProgress.value > 0.75f
                            }
                            setOpen(shouldOpen)
                        },
                        onDragCancel = { setOpen(calOpen) },
                    )
                }
                .semantics { contentDescription = grabLabel },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.line2),
            )
        }
        ZkDivider()
    }
}

@Composable
private fun MonthDayCells(
    grid: MonthGrid,
    selectedDay: LocalDate,
    today: LocalDate,
    openWork: Map<String, Int>,
    monthOpen: Boolean,
    expand: () -> Float,
    todayRingColor: Color,
    onPickDay: (LocalDate) -> Unit,
) {
    val c = Zk.colors
    Column(Modifier.fillMaxWidth()) {
        for (r in 0 until grid.rows) {
            Row(Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
                for (col in 0 until 7) {
                    val day = grid.days[r * 7 + col]
                    // Keyed by day so a new week or month shows its levels at once; only a change on the same day eases.
                    key(day) {
                        val isSelected = day == selectedDay
                        val isToday = day == today
                        val isOutOfMonth = day.monthValue != grid.month
                        val open = openWork[isoDay(day)] ?: 0
                        val level by animateFloatAsState(
                            targetValue = glassLevel(open),
                            animationSpec = tween(GLASS_LEVEL_MS, easing = DAILY_EASE),
                            label = "glass level",
                        )
                        val textColor = when {
                            isOutOfMonth && monthOpen -> c.t4
                            isSelected || isToday || open > 0 -> c.t1
                            isOutOfMonth || day.isBefore(today) -> c.t4
                            else -> c.t2
                        }
                        val weight = when {
                            isSelected -> FontWeight.SemiBold
                            isToday -> FontWeight.Medium
                            else -> FontWeight.Normal
                        }
                        val edgeColor = if (isToday) todayRingColor else c.line
                        val description = if (open > 0) "${longDayLabel(day)}, $open open" else longDayLabel(day)
                        val liquidClip = remember { Path() }

                        Box(
                            Modifier
                                .weight(1f)
                                .height(ROW_HEIGHT)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = longDayLabel(day),
                                ) { onPickDay(day) }
                                .semantics {
                                    contentDescription = description
                                    selected = isSelected
                                }
                                .drawBehind {
                                    val p = expand()
                                    // Days outside the month fade away as it opens, as on the web.
                                    val shown = if (isOutOfMonth) 1f - p else 1f
                                    if (shown <= 0f) return@drawBehind
                                    val bounds = glassBounds(p)
                                    val corner = glassCorner(p)
                                    if (level > 0f) {
                                        liquidClip.reset()
                                        liquidClip.addRoundRect(RoundRect(bounds, corner))
                                        clipPath(liquidClip) {
                                            val h = bounds.height * level
                                            drawRect(
                                                color = heat(level, c.glassEmpty, c.glassFull),
                                                topLeft = Offset(bounds.left, bounds.bottom - h),
                                                size = Size(bounds.width, h),
                                                alpha = shown,
                                            )
                                        }
                                    }
                                    drawGlassEdge(bounds, corner, GLASS_EDGE.toPx(), edgeColor, shown)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ZkText(
                                text = day.dayOfMonth.toString(),
                                style = Zk.type.label.copy(fontWeight = weight),
                                color = textColor,
                                align = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The glass centred in its cell, as the week ([expand] 0) opens into the month (1). */
private fun DrawScope.glassBounds(expand: Float): Rect {
    val w = lerp(STRIP_GLASS_WIDTH, MONTH_GLASS_SIZE, expand).toPx()
    val h = lerp(STRIP_GLASS_HEIGHT, MONTH_GLASS_SIZE, expand).toPx()
    return Rect(Offset((size.width - w) / 2f, (size.height - h) / 2f), Size(w, h))
}

private fun DrawScope.glassCorner(expand: Float): CornerRadius =
    CornerRadius(lerp(STRIP_GLASS_CORNER, MONTH_GLASS_CORNER, expand).toPx())

/** A stroke drawn inside [bounds], like the web's inset box-shadow. */
private fun DrawScope.drawGlassEdge(bounds: Rect, corner: CornerRadius, width: Float, color: Color, alpha: Float = 1f) {
    val half = width / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(bounds.left + half, bounds.top + half),
        size = Size(bounds.width - width, bounds.height - width),
        cornerRadius = CornerRadius(corner.x - half, corner.y - half),
        style = Stroke(width),
        alpha = alpha,
    )
}

/** The liquid's colour at [level], moving linearly in RGB from [empty] to [full] like the web's ramp. */
private fun heat(level: Float, empty: Color, full: Color): Color = Color(
    red = empty.red + (full.red - empty.red) * level,
    green = empty.green + (full.green - empty.green) * level,
    blue = empty.blue + (full.blue - empty.blue) * level,
)
