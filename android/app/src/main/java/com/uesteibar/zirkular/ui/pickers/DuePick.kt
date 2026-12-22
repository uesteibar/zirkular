package com.uesteibar.zirkular.ui.pickers

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.parseTime
import com.uesteibar.zirkular.replica.startTime
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * What the due date picker holds while it is open (web/src/ui/DueDatePicker.tsx). Without a time one tap on a day
 * chooses it, and that is all. Once the time is touched the choice is kept here until the picker closes, so a throw of
 * the ruler or a corrected time is one write.
 */
@Stable
class DuePick(saved: Due?, private val onPick: (Due?) -> Unit, private val onDismiss: () -> Unit) {
    /** What the issue or the draft has now. */
    var saved by mutableStateOf(saved)
    private var edit by mutableStateOf<Due?>(null)

    val due: Due? get() = edit ?: saved

    /** The choice waits for Done. */
    val held: Boolean get() = edit != null

    /** Apart from [due], so a ruler on its way does not redraw the calendar. */
    val day: String? by derivedStateOf { due?.day }
    val timed: Boolean by derivedStateOf { due?.time != null }

    /** The text in the field: a day, or a time while the due date has one. */
    var text by mutableStateOf("")
        private set

    /** The text was no time of day when Done was asked for. */
    var refused by mutableStateOf(false)
        private set

    /** The time from before someone typed: it comes back when the text is no time. */
    private var before: String? = null
    private var lastTime by mutableStateOf<String?>(null)

    /** The time under the pin. A ruler that folds away keeps its last place; null when there was none yet. */
    val rulerTime: String? get() = due?.time ?: lastTime

    val typedDay: String? get() = text.trim().takeIf { !timed && runCatching { LocalDate.parse(it) }.isSuccess }

    fun type(to: String) {
        text = to
        refused = false
        val time = due?.time ?: return
        val back = before ?: time.also { before = it }
        hold(parseTime(to) ?: back)
    }

    /** The time from the ruler: it takes over from the text. */
    fun setTime(time: String) {
        clearText()
        hold(time)
    }

    fun addTime(now: ZonedDateTime) {
        val day = typedDay ?: due?.day ?: isoDay(now.toLocalDate())
        clearText()
        edit = Due(day, startTime(day, now))
    }

    fun removeTime() {
        val was = due ?: return
        clearText()
        lastTime = was.time
        edit = Due(was.day)
    }

    fun pickDay(day: String) {
        val to = Due(day, due?.time)
        if (held) edit = to else finish(to)
    }

    /** The keyboard's Done. A text that is no day is still being typed. */
    fun submit() {
        if (timed || (held && text.isBlank())) return done()
        typedDay?.let { finish(Due(it)) }
    }

    fun done() {
        if (timed && text.isNotBlank() && parseTime(text) == null) {
            refused = true
            return
        }
        finish(typedDay?.let { Due(it) } ?: due)
    }

    /** A tap outside the card. */
    fun leave() = if (held) finish(due) else onDismiss()

    fun finish(to: Due?) {
        // The card shows the choice while it fades out.
        if (to != null) saved = to
        onPick(to)
        onDismiss()
    }

    private fun hold(time: String) {
        due?.let { edit = Due(it.day, time) }
    }

    private fun clearText() {
        text = ""
        before = null
        refused = false
    }
}
