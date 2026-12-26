package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Less than this over the keyboard does not fit a title, a search field and two rows. */
private val SHORT_ROOM = 240.dp

/** A phone held sideways with the keyboard up: sheets and pickers give up what they can of their height. */
@Composable
fun isRoomShort(): Boolean {
    val density = LocalDensity.current
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val keyboard = WindowInsets.ime
    val short by remember(density, screen, keyboard) {
        derivedStateOf { screen - with(density) { keyboard.getBottom(this).toDp() } < SHORT_ROOM }
    }
    return short
}
