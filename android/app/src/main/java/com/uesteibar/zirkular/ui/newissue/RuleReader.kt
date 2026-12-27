package com.uesteibar.zirkular.ui.newissue

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.repeat.RepeatPreviewer
import kotlinx.coroutines.CoroutineScope
import java.time.LocalDate

/* web/src/shell/useRuleRead.ts, ported one to one. */

/** A rule to read, and the words it came from. */
data class Asked(val rule: String, val field: DueField, val words: String)

/**
 * The server's reading of one rule at a time. The last answer stays while a newer rule is read; a rule that is refused,
 * or that cannot be read, leaves none.
 */
class RuleReader(scope: CoroutineScope, preview: suspend (RecurrencePreviewBody) -> RecurrencePreview) {
    var read by mutableStateOf<ReadRule?>(null)
        private set
    private var asked: Asked? = null
    private var key = ""
    private var failed = false
    private var stopped = false
    private val previewer = RepeatPreviewer(scope, preview).apply {
        onState = { said ->
            if (!said.reading) {
                failed = said.problem != null
                read = said.preview?.let { answer -> asked?.let { ReadRule(it.rule, it.field, it.words, answer) } }
            }
        }
    }

    /** Reads a rule that is new, or whose last read failed. It is read again on another day: its first day moves. */
    fun ask(next: Asked?, today: LocalDate) {
        stopped = false
        asked = next
        val wanted = next?.let { "${it.field} $today ${it.rule}" }.orEmpty()
        if (wanted != key || failed) {
            key = wanted
            previewer.type(next?.rule.orEmpty(), null)
        } else if (next != null) {
            read?.takeIf { it.words != next.words }?.let { read = it.copy(words = next.words) }
        }
    }

    /** Answers once the rule now wanted is read, however it goes: false when the reader was stopped first. */
    suspend fun settle(wanted: () -> Asked?, today: () -> LocalDate): Boolean {
        while (true) {
            ask(wanted(), today())
            val said = previewer.now()
            if (stopped) return false
            if (!said.reading && said.text == wanted()?.rule.orEmpty()) return true
        }
    }

    fun stop() {
        stopped = true
        key = ""
        previewer.stop()
    }
}
