package com.uesteibar.zirkular.ui.newissue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkChipLook
import com.uesteibar.zirkular.ui.icons.ZkIcons

/* The Repeat half of web/src/shell/DueFromWords.tsx. */

private const val NO_REPEAT = "Repeat"
private const val NOT_REPEAT = "Not a repeat"

/**
 * The repeat in the chip tray: what is set, in blue when words set it, and what words offer, with a part that takes it
 * and one that turns it down.
 */
@Composable
internal fun RepeatChips(now: RepeatNow, onOpen: () -> Unit, onAccept: () -> Unit, onRefuse: () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    val set = now.repeat?.preview?.sentence.takeIf { now.set != null }
    val offer = now.offer?.preview?.sentence
    // As for a date: only words that set or offer something new bring the tray to it.
    LaunchedEffect(set, offer) {
        if (set == null && offer == null) return@LaunchedEffect
        withFrameNanos {}
        requester.bringIntoView()
    }
    Row(
        Modifier.bringIntoViewRequester(requester),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (now.repeat != null || offer == null) {
            ZkChip(
                onOpen,
                label = now.repeat?.preview?.sentence ?: NO_REPEAT,
                icon = ZkIcons.Repeat,
                placeholder = now.repeat == null,
                look = if (now.set != null) ZkChipLook.Due else ZkChipLook.Filled,
            )
        }
        if (offer != null) WordsOffer("$offer?", ZkIcons.Repeat, NOT_REPEAT, onAccept, onRefuse)
    }
}

/** What is said, once, of a repeat that [words] set or that is offered. */
internal fun repeatSaid(now: RepeatNow, words: String?): String {
    val set = now.repeat?.preview?.sentence.takeIf { now.set != null }
    val offer = now.offer?.preview?.sentence
    return when {
        set != null -> "Repeat set: $set, from “$words”"
        offer != null -> "Repeat suggested: $offer"
        else -> ""
    }
}
