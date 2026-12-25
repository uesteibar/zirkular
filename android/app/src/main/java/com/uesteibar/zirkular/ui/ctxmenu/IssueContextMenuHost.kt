package com.uesteibar.zirkular.ui.ctxmenu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.ui.components.SavedWhileOpen
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.move.moveHold
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.PropertyPickers
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlin.math.roundToInt

private const val DISABLED_ALPHA = 0.4f
private val POPOVER_GAP = 8.dp
private val POPOVER_MARGIN = 12.dp

/** Where a long-pressed row or board card sits in root coordinates so the popover can anchor to it. */
data class CtxMenuAnchor(
    val key: String,
    val boundsInRoot: Rect,
    val pressInRoot: Offset,
)

/** Shared shell state for the issue row/card context menu and its opened ZIR-85 property picker. */
@Stable
class IssueContextMenuState {
    var menu by mutableStateOf<CtxMenuAnchor?>(null)
        private set
    var pickerKey by mutableStateOf<String?>(null)
        private set
    var pickerProperty by mutableStateOf<Property?>(null)
        private set

    /** The issue key whose row/card should stay highlighted while its context menu is open. */
    val highlightedKey: String?
        get() = menu?.key

    fun open(anchor: CtxMenuAnchor) {
        pickerProperty = null
        menu = anchor
    }

    fun dismissMenu() {
        menu = null
    }

    fun openPicker(key: String, property: Property) {
        menu = null
        pickerKey = key
        pickerProperty = property
    }

    fun dismissPicker() {
        // Keep pickerKey mounted so WaitingNote / AskClose dialogs inside PropertyPickers survive StatusPicker dismissal.
        pickerProperty = null
    }
}

@Composable
fun rememberIssueContextMenuState(): IssueContextMenuState = remember { IssueContextMenuState() }

/**
 * Mounted once in [com.uesteibar.zirkular.ui.shell.Shell]. Renders the anchored [ZkPopoverMenu]
 * (or [ZkActionSheet] when neither above nor below the row has room) and delegates all property
 * edits to ZIR-85's [PropertyPickers].
 */
@Composable
fun IssueContextMenuHost(
    state: IssueContextMenuState,
    server: String,
    me: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toasts: Toaster,
    writeScope: CoroutineScope,
    onMoveToProject: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val view = replicaState.view
    val writeRefusedReason = replicaState.writeRefusedReason
    val context = LocalContext.current
    val density = LocalDensity.current

    val propertyActions = remember(replica, writes, toasts, writeScope) {
        PropertyActions(writes, toasts, writeScope)
    }
    val ctxActions = remember(writes, toasts, writeScope, context) {
        CtxMenuActions(writes, toasts, writeScope, CtxMenuActions.systemClipboard(context))
    }

    val openMenu = state.menu
    val menuExists = openMenu == null || openMenu.key in view.issues
    LaunchedEffect(openMenu?.key, menuExists) {
        if (!menuExists) state.dismissMenu()
    }

    // Keep the last anchor remembered so close animations finish without jumping.
    var shownAnchor by remember { mutableStateOf<CtxMenuAnchor?>(null) }
    if (openMenu != null && menuExists) shownAnchor = openMenu
    var hostCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val marginPx = with(density) { POPOVER_MARGIN.toPx() }
    val gapPx = with(density) { POPOVER_GAP.toPx() }
    // The anchor stays while the menu closes, and so does the reason on its move row.
    val hold = shownAnchor?.let { moveHold(view, it.key, replica.now()) }
    val menuHeightPx = with(density) { estimateCtxMenuHeightDp(writeRefusedReason != null, hold != null).dp.toPx() }

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { hostCoords = it },
    ) {
        val anchor = shownAnchor
        if (anchor != null) {
            val hostRect = hostCoords?.takeIf { it.isAttached }?.boundsInRoot()
            val viewportWidth = hostRect?.width ?: anchor.boundsInRoot.width
            val viewportBottom = hostRect?.bottom ?: (anchor.boundsInRoot.bottom + menuHeightPx + marginPx)
            val safeTop = (hostRect?.top ?: 0f) + statusTopPx + marginPx
            // Popup's visible window height excludes both status and nav bars; keep safeBottom aligned so
            // ZkPopoverMenu never flips into a clipped position over the anchor row.
            val safeBottom = viewportBottom - statusTopPx - navBottomPx - marginPx
            val placement = chooseCtxMenuPlacement(
                anchorTopPx = anchor.boundsInRoot.top,
                anchorBottomPx = anchor.boundsInRoot.bottom,
                pressXPx = anchor.pressInRoot.x - (hostRect?.left ?: 0f),
                viewportWidthPx = viewportWidth,
                safeTopPx = safeTop,
                safeBottomPx = safeBottom,
                menuHeightPx = menuHeightPx,
                gapPx = gapPx,
            )

            val visible = openMenu != null && menuExists
            val asSheet = placement.presentation == CtxMenuPresentation.Sheet
            val issue = view.issues[anchor.key]

            val hostOrigin = hostRect?.topLeft ?: Offset.Zero
            val localLeft = anchor.boundsInRoot.left - hostOrigin.x
            val localTop = anchor.boundsInRoot.top - hostOrigin.y

            Box(
                Modifier
                    .offset { IntOffset(localLeft.roundToInt(), localTop.roundToInt()) }
                    .size(
                        width = with(density) { anchor.boundsInRoot.width.toDp() },
                        height = with(density) { anchor.boundsInRoot.height.toDp() },
                    ),
            ) {
                ZkPopoverMenu(
                    expanded = visible && !asSheet,
                    onDismiss = { state.dismissMenu() },
                    alignEnd = placement.alignEnd,
                ) {
                    CtxMenuItems(
                        issueKey = anchor.key,
                        server = server,
                        writeRefusedReason = writeRefusedReason,
                        moveHold = hold,
                        state = state,
                        ctxActions = ctxActions,
                        onMoveToProject = onMoveToProject,
                    )
                }
            }

            ZkActionSheet(
                visible = visible && asSheet,
                onDismiss = { state.dismissMenu() },
                kicker = anchor.key,
                title = issue?.title,
            ) {
                CtxMenuItems(
                    issueKey = anchor.key,
                    server = server,
                    writeRefusedReason = writeRefusedReason,
                    moveHold = hold,
                    state = state,
                    ctxActions = ctxActions,
                    onMoveToProject = onMoveToProject,
                )
            }
        }
    }

    val currentPickerKey = state.pickerKey
    if (currentPickerKey != null) {
        // Which issue these are for is not saved, so what is typed in them is not either.
        SavedWhileOpen(open = false) {
            PropertyPickers(
                open = state.pickerProperty,
                key = currentPickerKey,
                replica = view,
                me = me,
                writeRefusedReason = writeRefusedReason,
                actions = propertyActions,
                onDismiss = { state.dismissPicker() },
            )
        }
    }
}

@Composable
private fun ColumnScope.CtxMenuItems(
    issueKey: String,
    server: String,
    writeRefusedReason: String?,
    moveHold: String?,
    state: IssueContextMenuState,
    ctxActions: CtxMenuActions,
    onMoveToProject: (String) -> Unit,
) {
    if (writeRefusedReason != null) {
        ZkWriteDisabledNote(
            writeRefusedReason,
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
    CTX_MENU_GROUPS.forEachIndexed { groupIdx, group ->
        if (groupIdx > 0) ZkPopoverDivider()
        group.forEach { entry ->
            val enabled = entry.isEnabled(writeRefusedReason, moveHold)
            ZkPopoverItem(
                label = entry.label,
                icon = iconFor(entry.action),
                chevron = entry.hasChevron,
                strong = entry.destructive,
                note = entry.note(moveHold),
                modifier = if (!enabled) Modifier.alpha(DISABLED_ALPHA) else Modifier,
                onClick = {
                    if (!enabled) return@ZkPopoverItem
                    when (val action = entry.action) {
                        is CtxMenuAction.Pick -> state.openPicker(issueKey, action.property)
                        CtxMenuAction.MoveToProject -> {
                            state.dismissMenu()
                            onMoveToProject(issueKey)
                        }
                        CtxMenuAction.CopyLink -> {
                            state.dismissMenu()
                            ctxActions.copyLink(server, issueKey)
                        }
                        CtxMenuAction.CopyKey -> {
                            state.dismissMenu()
                            ctxActions.copyKey(issueKey)
                        }
                        CtxMenuAction.Delete -> {
                            state.dismissMenu()
                            ctxActions.deleteFromList(issueKey)
                        }
                    }
                },
            )
        }
    }
}

private fun iconFor(action: CtxMenuAction): ImageVector = when (action) {
    is CtxMenuAction.Pick -> when (action.property) {
        Property.Status -> ZkIcons.CircleDot
        Property.Assignee -> ZkIcons.UserRound
        Property.Labels -> ZkIcons.Tag
        Property.Epic -> ZkIcons.Layers
        Property.Complexity -> ZkIcons.Gauge
        Property.Parent -> ZkIcons.CornerDownRight
        Property.Due -> ZkIcons.Calendar
    }
    CtxMenuAction.MoveToProject -> ZkIcons.FolderInput
    CtxMenuAction.CopyLink -> ZkIcons.Link
    CtxMenuAction.CopyKey -> ZkIcons.Hash
    CtxMenuAction.Delete -> ZkIcons.Trash2
}
