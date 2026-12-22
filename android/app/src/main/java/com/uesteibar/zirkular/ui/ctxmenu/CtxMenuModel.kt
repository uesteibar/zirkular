package com.uesteibar.zirkular.ui.ctxmenu

import com.uesteibar.zirkular.ui.move.MOVE_LABEL
import com.uesteibar.zirkular.ui.pickers.Property

/**
 * Matches the web's 520 ms long-press threshold (`web/src/ctxmenu/triggers.ts`), while honoring a
 * longer Android accessibility touch-and-hold delay when the user has raised it.
 */
const val CTX_LONG_PRESS_MS = 520L

fun effectiveLongPressMs(systemLongPressMs: Long): Long = maxOf(CTX_LONG_PRESS_MS, systemLongPressMs)

/** What tapping a context menu item does. */
sealed interface CtxMenuAction {
    data class Pick(val property: Property) : CtxMenuAction
    data object MoveToProject : CtxMenuAction
    data object CopyLink : CtxMenuAction
    data object CopyKey : CtxMenuAction
    data object Delete : CtxMenuAction
}

data class CtxMenuEntry(
    val id: String,
    val label: String,
    val action: CtxMenuAction,
    val destructive: Boolean = false,
    val requiresOnline: Boolean = false,
) {
    val hasChevron: Boolean get() = action is CtxMenuAction.Pick || action is CtxMenuAction.MoveToProject
    fun isEnabled(writeRefusedReason: String?, moveHold: String? = null): Boolean =
        (!requiresOnline || writeRefusedReason == null) && note(moveHold) == null

    /** The line under a row that a claim disables: only the move's, from [com.uesteibar.zirkular.ui.move.moveHold]. */
    fun note(moveHold: String?): String? = moveHold.takeIf { action == CtxMenuAction.MoveToProject }
}

/** Exact item order and grouping from `web/src/ctxmenu/ContextMenu.tsx`. */
val CTX_MENU_GROUPS: List<List<CtxMenuEntry>> = listOf(
    listOf(
        CtxMenuEntry("status", "Status", CtxMenuAction.Pick(Property.Status)),
        CtxMenuEntry("assignee", "Assignee", CtxMenuAction.Pick(Property.Assignee)),
        CtxMenuEntry("labels", "Labels", CtxMenuAction.Pick(Property.Labels)),
        CtxMenuEntry("epic", "Epic", CtxMenuAction.Pick(Property.Epic)),
        CtxMenuEntry("complexity", "Complexity", CtxMenuAction.Pick(Property.Complexity)),
        CtxMenuEntry("parent", "Make sub-issue of…", CtxMenuAction.Pick(Property.Parent)),
        CtxMenuEntry("project", MOVE_LABEL, CtxMenuAction.MoveToProject, requiresOnline = true),
    ),
    listOf(
        CtxMenuEntry("link", "Copy link", CtxMenuAction.CopyLink),
        CtxMenuEntry("key", "Copy key", CtxMenuAction.CopyKey),
    ),
    listOf(
        CtxMenuEntry("delete", "Delete issue", CtxMenuAction.Delete, destructive = true, requiresOnline = true),
    ),
)

fun issueLinkUrl(server: String, key: String): String = server.trimEnd('/') + "/issue/" + key

/** How the context menu is presented relative to its anchor row or card. */
enum class CtxMenuPresentation {
    PopoverBelow,
    PopoverAbove,
    Sheet,
}

data class CtxMenuPlacement(
    val presentation: CtxMenuPresentation,
    val alignEnd: Boolean,
)

/**
 * Estimates the popover card height in dp: 10 rows (44 dp each) + 2 dividers (11 dp each) +
 * vertical padding (12 dp), plus the offline note banner and the line under a claimed issue's move row
 * when shown.
 */
fun estimateCtxMenuHeightDp(offlineNoteVisible: Boolean, moveNoteVisible: Boolean = false): Float {
    val rowCount = CTX_MENU_GROUPS.sumOf { it.size }
    val dividerCount = (CTX_MENU_GROUPS.size - 1).coerceAtLeast(0)
    val base = rowCount * 44f + dividerCount * 11f + 12f
    return base + (if (offlineNoteVisible) 52f else 0f) + (if (moveNoteVisible) 16f else 0f)
}

/**
 * Anchors a [ZkPopoverMenu] below the row when there is room, above the row otherwise, and falls
 * back to a bottom sheet when neither side fits inside `[safeTopPx, safeBottomPx]`.
 */
fun chooseCtxMenuPlacement(
    anchorTopPx: Float,
    anchorBottomPx: Float,
    pressXPx: Float,
    viewportWidthPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    menuHeightPx: Float,
    gapPx: Float,
): CtxMenuPlacement {
    val spaceBelow = safeBottomPx - (anchorBottomPx + gapPx)
    val spaceAbove = (anchorTopPx - gapPx) - safeTopPx
    val presentation = when {
        spaceBelow >= menuHeightPx -> CtxMenuPresentation.PopoverBelow
        spaceAbove >= menuHeightPx -> CtxMenuPresentation.PopoverAbove
        else -> CtxMenuPresentation.Sheet
    }
    val alignEnd = pressXPx > viewportWidthPx / 2f
    return CtxMenuPlacement(presentation = presentation, alignEnd = alignEnd)
}
