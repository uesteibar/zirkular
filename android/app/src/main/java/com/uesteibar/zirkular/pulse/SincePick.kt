package com.uesteibar.zirkular.pulse

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * What the period list holds while it picks a moment. It is one request: it is kept here until Done, or until a tap
 * outside the card after a change, as the due date picker does. The other ways out of the card drop it.
 */
@Stable
class SincePick(private val onPick: (String) -> Unit, private val onDismiss: () -> Unit) {
    /** The moment shown; null while the days and the ruler are not. */
    var at by mutableStateOf<Long?>(null)
        private set

    /** The reader did something to it, opening it counts. */
    var changed by mutableStateOf(false)
        private set

    /** The list opens with a moment already picked. */
    fun show(moment: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()) {
        at = sinceStart(moment, now, zone)
    }

    /** The row was tapped: the picker starts where the period shown does. */
    fun open(from: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()) {
        if (at == null) change(sinceStart(from, now, zone))
    }

    fun pickDay(day: LocalDate, now: Long, zone: ZoneId = ZoneId.systemDefault()) {
        change(onDay(at ?: return, day, now, zone))
    }

    /** The time from the ruler, `HH:MM`, on the day shown. */
    fun setTime(time: String, now: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val day = Instant.ofEpochMilli(at ?: return).atZone(zone).toLocalDate()
        change(minOf(atTime(day, LocalTime.parse(time), zone), sinceStart(now, now, zone)))
    }

    fun done() {
        if (changed) onPick(at.toString())
        onDismiss()
    }

    /** A tap outside the card. */
    fun leave() = done()

    private fun change(to: Long) {
        at = to
        changed = true
    }
}
