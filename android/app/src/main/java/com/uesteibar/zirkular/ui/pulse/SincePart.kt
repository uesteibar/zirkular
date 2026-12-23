package com.uesteibar.zirkular.ui.pulse

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.pulse.SincePick
import com.uesteibar.zirkular.pulse.sinceDays
import com.uesteibar.zirkular.replica.LAST_STEP
import com.uesteibar.zirkular.replica.stepOf
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.pickers.DONE_WIDTH
import com.uesteibar.zirkular.ui.pickers.FOOT_ROW
import com.uesteibar.zirkular.ui.pickers.TODAY_TONE
import com.uesteibar.zirkular.ui.pickers.TimeRuler
import com.uesteibar.zirkular.ui.theme.TABULAR
import com.uesteibar.zirkular.ui.theme.Zk
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DayCircle = 40.dp
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.US)
private val FULL_DATE = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US)

/** Under the periods, once a moment is being picked: the last days, the ruler and Done. */
@Composable
internal fun SincePart(pick: SincePick, now: ZonedDateTime, open: Boolean) {
    val c = Zk.colors
    AnimatedVisibility(pick.at != null, enter = expandVertically() + fadeIn()) {
        val moment = Instant.ofEpochMilli(pick.at ?: return@AnimatedVisibility).atZone(now.zone)
        val at = now.toInstant().toEpochMilli()
        val today = now.toLocalDate()
        Column(Modifier.fillMaxWidth()) {
            ZkDivider(Modifier.padding(horizontal = 12.dp), color = c.line2)
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp)) {
                for (day in sinceDays(at, now.zone)) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SinceDay(day, day == moment.toLocalDate(), day == today) { pick.pickDay(day, at, now.zone) }
                    }
                }
            }
            TimeRuler(
                time = moment.format(TIME),
                // Closed while the card goes, so it does not keep the edges of the screen from the system.
                open = open,
                onTime = { pick.setTime(it, at, now.zone) },
                modifier = Modifier.padding(horizontal = 12.dp),
                // Today stops at now.
                last = if (moment.toLocalDate() == today) stepOf(now.format(TIME)).toInt() else LAST_STEP,
            )
            ZkDivider(Modifier.padding(horizontal = 12.dp), color = c.line2)
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
                ZkButton("Done", pick::done, Modifier.padding(end = 4.dp).height(FOOT_ROW).widthIn(min = DONE_WIDTH))
            }
        }
    }
}

@Composable
private fun SinceDay(day: LocalDate, chosen: Boolean, today: Boolean, onPick: () -> Unit) {
    val c = Zk.colors
    val ink = if (chosen) c.onInk else c.t1
    val ring = when {
        chosen -> Modifier.background(c.ink)
        today -> Modifier.border(1.dp, lerp(c.line2, c.t4, TODAY_TONE), CircleShape)
        else -> Modifier
    }
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onPick)
            .clearAndSetSemantics {
                contentDescription = day.format(FULL_DATE)
                selected = chosen
                role = Role.Button
                onClick {
                    onPick()
                    true
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ZkText(day.format(WEEKDAY).take(2), style = Zk.type.label, color = c.t3, align = TextAlign.Center)
        Box(Modifier.padding(top = 4.dp).size(DayCircle).clip(CircleShape).then(ring), contentAlignment = Alignment.Center) {
            ZkText(day.dayOfMonth.toString(), style = Zk.type.body.copy(fontFeatureSettings = TABULAR), color = ink, align = TextAlign.Center)
        }
    }
}
