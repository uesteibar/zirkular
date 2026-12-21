package com.uesteibar.zirkular.ui.recurring

import androidx.compose.runtime.Composable
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.icons.ZkIcons

private const val PAUSE_ITEM = "Pause recurring issue"
private const val RESUME_ITEM = "Resume recurring issue"
private const val DELETE_ITEM = "Delete recurring issue"

/** A recurring issue's `…` menu, on its page and on its row in the list: Pause or Resume, then Delete. */
@Composable
fun RecurrenceMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    paused: Boolean,
    onPaused: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    ZkPopoverMenu(expanded, onDismiss) {
        if (paused) {
            ZkPopoverItem(RESUME_ITEM, icon = ZkIcons.Play, onClick = { onDismiss(); onPaused(false) })
        } else {
            ZkPopoverItem(PAUSE_ITEM, icon = ZkIcons.Pause, onClick = { onDismiss(); onPaused(true) })
        }
        ZkPopoverDivider()
        ZkPopoverItem(DELETE_ITEM, icon = ZkIcons.Trash2, strong = true, onClick = { onDismiss(); onDelete() })
    }
}
