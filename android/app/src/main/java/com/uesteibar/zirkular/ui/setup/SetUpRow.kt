package com.uesteibar.zirkular.ui.setup

import androidx.compose.runtime.Composable
import com.uesteibar.zirkular.ui.components.ZkMenuDivider
import com.uesteibar.zirkular.ui.components.ZkMenuProgressRow
import com.uesteibar.zirkular.ui.shell.Place

/** The way back to the page, in the menu of the pill until the steps are over. */
@Composable
fun SetUpRow(on: Steps.On, onOpen: () -> Unit) {
    ZkMenuProgressRow(Place.GetStarted.icon, Place.GetStarted.label, on.next, "${on.done} of ${on.rows.size}", onOpen)
    ZkMenuDivider()
}
