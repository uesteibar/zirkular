package com.uesteibar.zirkular.ui.pickers

import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.localMoment
import com.uesteibar.zirkular.replica.monthGrid
import com.uesteibar.zirkular.replica.monthTitle
import com.uesteibar.zirkular.replica.openOn
import com.uesteibar.zirkular.replica.startTime
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.TABULAR
import com.uesteibar.zirkular.ui.theme.Zk
import java.time.ZonedDateTime
import kotlin.math.abs

/** Fast at first and a long, soft end: the ruler's fold, the calendar's height and the digits share it. */
internal val PICKER_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private const val MONTH_MS = 300
private const val DIGIT_MS = 160
private val DIGIT_TRAVEL = 7.dp
internal val FOOT_ROW = 44.dp
internal val DONE_WIDTH = 92.dp
private val CLOCK = 16.dp

/** What the days take. The low ones let six weeks and the ruler fit on a small phone. */
private enum class CalendarSize(val names: Dp, val week: Dp, val day: Dp) {
    Full(30.dp, 44.dp, 40.dp),
    Low(18.dp, 36.dp, 34.dp),
}

/** From this height of the window six full weeks fit with the ruler open. */
private val FULL_FROM = 740.dp

/** Between the outline and the faint text: the ring around today. */
internal const val TODAY_TONE = 0.7f

private const val TYPE_A_DAY = "Type a date, 2026-12-24"
private const val TYPE_A_TIME = "Type a time, 15:30"
private const val NO_DUE_DATE = "No due date"
private const val ALREADY_PAST = "already past"
private const val NOT_A_TIME = "Not a time of day"

private val WEEKDAYS = listOf("M", "T", "W", "T", "F", "S", "S")
private const val MONTHS_IN_YEAR = 12

/**
 * The due date picker shared by [PropertyPickers], the Daily date sheet ("Pick date…") and
 * [com.uesteibar.zirkular.ui.newissue.DraftPickers]: a calendar, and a ruler for an optional time. [DuePick] says when
 * a choice goes to [onPick].
 */
@Composable
fun DueDatePickerCard(
    visible: Boolean,
    due: Due?,
    onPick: (Due?) -> Unit,
    onDismiss: () -> Unit,
    refused: String? = null,
) {
    val now = rememberNow()
    val today = now.toLocalDate()
    val tell by rememberUpdatedState(onPick)
    val dismiss by rememberUpdatedState(onDismiss)
    // One for each time it opens. The last one stays while the card fades out.
    val openings = remember { intArrayOf(0) }
    val opening = remember(visible) { if (visible) ++openings[0] else openings[0] }
    val pick = remember(opening) { DuePick(due, { tell(it) }, { dismiss() }) }
    SideEffect { if (visible) pick.saved = due }

    var shown by remember(opening) { mutableStateOf(openOn(due?.day, today)) }
    // An open keyboard belongs to a field behind the card: take it, or the typed time lands there.
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val takesKeyboard = remember(opening) { ime.getBottom(density) > 0 }

    val size = if (windowHeight() < FULL_FROM) CalendarSize.Low else CalendarSize.Full
    val list = rememberLazyListState()
    // The row for a typed day comes above what is in view when the keyboard leaves little room.
    LaunchedEffect(pick.typedDay) { list.requestScrollToItem(0) }

    ZkPickerCard(
        visible = visible,
        title = "Due date",
        onDismiss = onDismiss,
        query = pick.text,
        onQueryChange = pick::type,
        searchPlaceholder = if (pick.timed) TYPE_A_TIME else TYPE_A_DAY,
        autoFocus = takesKeyboard,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        onSubmit = pick::submit,
        onScrimTap = pick::leave,
        listState = list,
        listModifier = Modifier.animateContentSize(tween(MONTH_MS, easing = PICKER_EASE)),
        footer = { DueTimePart(pick, now) },
    ) {
        pickerNotes(refused)
        pick.typedDay?.let { day ->
            item("typed") { ZkPickerRow("Set to ${dueLabel(day, today)}", { pick.pickDay(day) }, icon = ZkIcons.Calendar) }
        }
        calendar(size, shown, { shown = it }, pick.day, isoDay(today), pick::pickDay)
    }
}

/** From the system: `LocalWindowInfo` keeps the old size when the theme and the size change at once. */
@Composable
private fun windowHeight(): Dp {
    val context = LocalContext.current
    val height = remember(context, LocalConfiguration.current) {
        context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.height()
    }
    return with(LocalDensity.current) { height.toDp() }
}

private fun LazyListScope.calendar(
    size: CalendarSize,
    shown: Pair<Int, Int>,
    show: (Pair<Int, Int>) -> Unit,
    selected: String?,
    today: String,
    onPick: (String) -> Unit,
) {
    val (year, month) = shown
    item("month") {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ZkText(monthTitle(year, month), Modifier.weight(1f), style = Zk.type.bodyStrong.copy(fontWeight = FontWeight.SemiBold))
            ZkIconButton(ZkIcons.ChevronLeft, "Previous month", {
                show(if (month == 1) year - 1 to MONTHS_IN_YEAR else year to month - 1)
            }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp)
            ZkIconButton(ZkIcons.ChevronRight, "Next month", {
                show(if (month == MONTHS_IN_YEAR) year + 1 to 1 else year to month + 1)
            }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp)
        }
    }
    item("weekdays") {
        Row(Modifier.fillMaxWidth().height(size.names).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            WEEKDAYS.forEach { ZkText(it, Modifier.weight(1f), style = Zk.type.caption, color = Zk.colors.t3, align = TextAlign.Center) }
        }
    }
    val weeks = monthGrid(year, month)
    items(weeks.size, key = { "w-$year-$month-$it" }) { w ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            weeks[w].forEach { day ->
                Box(Modifier.weight(1f).height(size.week), contentAlignment = Alignment.Center) {
                    if (day != null) DayCell(day, size.day, selected = day == selected, today = day == today) { onPick(day) }
                }
            }
        }
    }
}

@Composable
private fun DayCell(day: String, size: Dp, selected: Boolean, today: Boolean, onClick: () -> Unit) {
    val c = Zk.colors
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(c.ink) else if (today) Modifier.border(1.dp, lerp(c.line2, c.t4, TODAY_TONE), CircleShape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ZkText(
            day.takeLast(2).trimStart('0'),
            style = Zk.type.body.copy(fontFeatureSettings = TABULAR),
            color = if (selected) c.onInk else c.t1,
            align = TextAlign.Center,
        )
    }
}

/** Under the calendar, in view while it scrolls: the time, its ruler, and the ways out. */
@Composable
private fun DueTimePart(pick: DuePick, now: ZonedDateTime) {
    val c = Zk.colors
    ZkDivider(Modifier.padding(horizontal = 12.dp), color = c.line2)
    if (pick.timed) TimeLine(pick, now) else AddTime { pick.addTime(now) }
    TimeRuler(
        time = pick.rulerTime ?: startTime(isoDay(now.toLocalDate()), now),
        open = pick.timed,
        onTime = pick::setTime,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
    ZkDivider(Modifier.padding(horizontal = 12.dp), color = c.line2)
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (pick.timed || pick.held) {
            QuietButton(NO_DUE_DATE) { pick.finish(null) }
            Spacer(Modifier.weight(1f))
            ZkButton("Done", pick::done, Modifier.padding(end = 4.dp).height(FOOT_ROW).widthIn(min = DONE_WIDTH))
        } else {
            QuietButton("Today") { pick.finish(Due(isoDay(now.toLocalDate()))) }
            Spacer(Modifier.weight(1f))
            QuietButton(NO_DUE_DATE, enabled = pick.day != null) { pick.finish(null) }
        }
    }
}

@Composable
private fun AddTime(onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .height(FOOT_ROW)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(ZkIcons.Clock, tint = c.t2, size = CLOCK)
        Spacer(Modifier.width(10.dp))
        ZkText("Add time", color = c.t2)
    }
}

/** The time of the choice, with a box around it when the text in the field was no time. */
@Composable
private fun TimeLine(pick: DuePick, now: ZonedDateTime) {
    val c = Zk.colors
    val (day, time) = pick.due ?: return
    if (time == null) return
    Row(Modifier.fillMaxWidth().height(50.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkIcon(ZkIcons.Clock, tint = c.t3, size = CLOCK)
        Spacer(Modifier.width(3.dp))
        Box(
            Modifier
                .heightIn(min = 32.dp)
                .then(if (pick.refused) Modifier.border(1.5.dp, c.ink, RoundedCornerShape(7.dp)) else Modifier)
                .padding(horizontal = 7.dp)
                .clearAndSetSemantics {
                    contentDescription = time
                    if (pick.refused) error(NOT_A_TIME)
                },
            contentAlignment = Alignment.Center,
        ) { RollingTime(time) }
        val past = localMoment(day, time, now.zone) <= now.toInstant().toEpochMilli()
        ZkText(
            if (past) ALREADY_PAST else "",
            Modifier.padding(start = 3.dp).weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = Zk.type.secondary,
            color = c.t3,
        )
        ZkIconButton(ZkIcons.X, "Remove time", pick::removeTime, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 18.dp, tint = c.t3)
    }
}

/** The digits, and the ones they roll from. */
private class Shown(val time: String, before: Shown?) {
    private val at = SystemClock.uptimeMillis()

    /** Null when they do not roll. In a throw a digit that starts over on each frame is never there to read. */
    val from: String? = before?.takeIf { at - it.at >= DIGIT_MS }?.time
}

/** The time in digits. The ones that change come in from below when it gets later, from above when earlier. */
@Composable
private fun RollingTime(time: String) {
    val style = Zk.type.bodyStrong.copy(fontSize = 17.sp, fontFeatureSettings = TABULAR)
    val last = remember { arrayOfNulls<Shown>(1) }
    val shown = remember(time) { Shown(time, last[0]).also { last[0] = it } }
    Row {
        time.forEachIndexed { i, digit ->
            val side = shown.from?.takeIf { it[i] != digit }?.let { if (time > it) 1f else -1f } ?: 0f
            RollingDigit(digit, side, shown, style)
        }
    }
}

/** Rolls in once for each [change], from [side]: 1 is below, -1 above, 0 does not move. */
@Composable
private fun RollingDigit(digit: Char, side: Float, change: Any, style: TextStyle) {
    val scope = rememberCoroutineScope()
    val way = remember(change) { Animatable(if (scope.motionOff) 0f else side) }
    LaunchedEffect(way) { way.animateTo(0f, tween(DIGIT_MS, easing = PICKER_EASE)) }
    ZkText(
        digit.toString(),
        Modifier.graphicsLayer {
            translationY = way.value * DIGIT_TRAVEL.toPx()
            alpha = 1f - abs(way.value)
        },
        style = style,
    )
}

/** Only words, at the edge of the card's text. */
@Composable
private fun QuietButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Zk.colors
    Box(
        Modifier
            .height(FOOT_ROW)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { ZkText(label, color = if (enabled) c.t2 else c.t4) }
}
