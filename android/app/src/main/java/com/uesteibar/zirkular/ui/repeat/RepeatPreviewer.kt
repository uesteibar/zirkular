package com.uesteibar.zirkular.ui.repeat

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Reads the Repeat field on the server once the typing pauses; an answer to an older text is dropped. */
class RepeatPreviewer(
    private val scope: CoroutineScope,
    private val read: suspend (RecurrencePreviewBody) -> RecurrencePreview,
) {
    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    /** Hears each state as it is set, for a reader that is not a screen. */
    var onState: (PreviewState) -> Unit = {}

    private var pending: Job? = null
    private var asked = 0

    fun type(text: String, tz: String?) {
        stop()
        if (text.isBlank()) {
            tell(PreviewState(text = text, tz = tz))
            return
        }
        tell(_state.value.copy(text = text, tz = tz, reading = true))
        val ask = ++asked
        pending = scope.launch {
            delay(PREVIEW_DEBOUNCE_MS)
            send(ask)
        }
    }

    /** Reads the field now rather than after the pause, and answers what the server read. */
    suspend fun now(): PreviewState {
        if (!_state.value.reading) return _state.value
        stop()
        send(++asked)
        return _state.value
    }

    fun stop() {
        pending?.cancel()
        pending = null
    }

    private suspend fun send(ask: Int) {
        val (text, tz) = _state.value.let { it.text to it.tz }
        val answer = try {
            Result.success(read(previewBody(text, tz)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        if (ask != asked) return
        tell(
            answer.fold(
                onSuccess = { _state.value.copy(reading = false, preview = it, problem = null) },
                onFailure = { _state.value.copy(reading = false, preview = null, problem = teachingOf(it)) },
            ),
        )
    }

    private fun tell(next: PreviewState) {
        _state.value = next
        onState(next)
    }
}
