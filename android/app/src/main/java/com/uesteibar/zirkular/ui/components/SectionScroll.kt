package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Keeps the item at [index] at the top of a list while the data around it arrives, until the reader
 * touches the list or leaves the page. Then [onDone] runs, so the next visit starts where it was left.
 * Null [index] scrolls nowhere. Put the returned modifier on the list.
 */
@Composable
fun scrollToSection(listState: LazyListState, index: Int?, onDone: () -> Unit): Modifier {
    val done by rememberUpdatedState(onDone)
    if (index != null) {
        LaunchedEffect(listState, index) {
            snapshotFlow {
                val layout = listState.layoutInfo
                layout.totalItemsCount to layout.visibleItemsInfo.map { it.size }
            }
                .distinctUntilChanged()
                .collect { (count, _) -> if (index < count) listState.scrollToItem(index) }
        }
        DisposableEffect(Unit) { onDispose { done() } }
    }
    // Always on the list: taking it off at the first touch would restart the list's own gesture and lose that drag.
    return Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            done()
        }
    }
}
