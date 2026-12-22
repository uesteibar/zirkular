package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos

/** About two screens of Activity: what the first frame builds. */
private const val FIRST = 30

/** What each frame after it adds. */
private const val BATCH = 15

/** A list that came in parts is whole from then on, whatever arrives. */
internal const val WHOLE = Int.MAX_VALUE

/**
 * How many items a list may hold, a frame after it held up to [built] of [total]. The rest comes a batch at a time,
 * and a list that fits keeps room for what arrives live.
 */
internal fun nextBuilt(built: Int, total: Int): Int = when {
    total <= built -> maxOf(built, total + BATCH)
    total - built <= BATCH -> WHOLE
    else -> built + BATCH
}

/**
 * How many items of a list of [total] to build. The page is one column, which builds all of them: with a long history
 * that holds up its first frame. So the first ones come at once and the rest below them, a batch each frame.
 */
@Composable
internal fun rememberBuilt(total: Int): MutableIntState {
    // Saved, so that a page come back to is as tall as it was left, and keeps its place.
    val built = rememberSaveable { mutableIntStateOf(FIRST) }
    LaunchedEffect(total) {
        while (nextBuilt(built.intValue, total) > built.intValue) {
            withFrameNanos { built.intValue = nextBuilt(built.intValue, total) }
        }
    }
    return built
}
