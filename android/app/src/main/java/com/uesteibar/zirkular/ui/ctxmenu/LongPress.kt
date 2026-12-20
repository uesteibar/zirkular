package com.uesteibar.zirkular.ui.ctxmenu

import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange

/**
 * Waits [timeoutMs] for [down] to remain pressed without moving past touch slop or being
 * consumed (for example by a parent scroll container). Returns the latest [PointerInputChange]
 * once the threshold expires, or null if released, moved past slop, or cancelled earlier.
 */
suspend fun AwaitPointerEventScope.awaitIssueLongPress(
    down: PointerInputChange,
    timeoutMs: Long = effectiveLongPressMs(viewConfiguration.longPressTimeoutMillis),
): PointerInputChange? {
    val slop = viewConfiguration.touchSlop
    var latest = down
    val cancelledBeforeTimeout = withTimeoutOrNull(timeoutMs) {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
            if (!change.pressed || change.isConsumed) return@withTimeoutOrNull true
            if ((change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
            latest = change
        }
    }
    return if (cancelledBeforeTimeout == null) latest else null
}
