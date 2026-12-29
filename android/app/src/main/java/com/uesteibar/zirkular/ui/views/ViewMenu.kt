package com.uesteibar.zirkular.ui.views

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.icons.ZkIcons

private const val DISABLED_ALPHA = 0.4f

/** The items of a view's menu, inside a popover: its pill's, or the page's with the project's items under them. */
@Composable
fun ViewMenuItems(actions: List<ViewMenuAction>, canWrite: Boolean, onDismiss: () -> Unit, onAction: (ViewMenuAction) -> Unit) {
    actions.forEach { action ->
        if (action == ViewMenuAction.Delete) ZkPopoverDivider()
        val enabled = canWrite || action == ViewMenuAction.CopyLink
        ZkPopoverItem(
            label = action.label,
            icon = iconOf(action),
            strong = action == ViewMenuAction.Delete,
            modifier = if (enabled) Modifier else Modifier.alpha(DISABLED_ALPHA),
            onClick = {
                if (enabled) {
                    onDismiss()
                    onAction(action)
                }
            },
        )
    }
}

private fun iconOf(action: ViewMenuAction): ImageVector = when (action) {
    ViewMenuAction.Edit -> ZkIcons.Pencil
    ViewMenuAction.Duplicate -> ZkIcons.Copy
    ViewMenuAction.CopyLink -> ZkIcons.Link
    ViewMenuAction.MoveLeft -> ZkIcons.ArrowLeft
    ViewMenuAction.MoveRight -> ZkIcons.ArrowRight
    ViewMenuAction.Delete -> ZkIcons.Trash2
}
