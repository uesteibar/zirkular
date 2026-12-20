package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Drop
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.byRank
import com.uesteibar.zirkular.replica.doneRecent
import com.uesteibar.zirkular.replica.dropRefusal
import com.uesteibar.zirkular.replica.lockOwner
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.replica.planMove
import com.uesteibar.zirkular.replica.staysInProject
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.ctxmenu.awaitIssueLongPress
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.pillBottomPadding
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating
import java.time.LocalDate
import kotlin.math.roundToInt

private val COL_MAX_WIDTH = 360.dp
private val COL_MIN_WIDTH = 220.dp
private val DONE_COLLAPSED_WIDTH = 140.dp
private val COL_GAP = 12.dp
private val BOARD_PAD = 16.dp
private val CARD_RADIUS = 12.dp
private val CARD_SHAPE = RoundedCornerShape(CARD_RADIUS)
private val META_PILL_SHAPE = RoundedCornerShape(8.dp)
private val EDGE_SCROLL_ZONE = 56.dp

data class CellKey(val laneId: String, val status: String)

data class CardRef(
    val issue: Issue,
    val laneId: String,
    val status: String,
    val coords: LayoutCoordinates,
)

data class CardHit(
    val issue: Issue,
    val laneId: String,
    val status: String,
    val rectInRoot: Rect,
)

data class CellRef(
    val lane: Lane,
    val status: String,
    val collapsed: Boolean,
    val coords: LayoutCoordinates,
)

data class CellHit(
    val lane: Lane,
    val status: String,
    val rectInRoot: Rect,
    val collapsed: Boolean,
)

data class ActiveDrag(
    val issue: Issue,
    val originLaneId: String,
    val originStatus: String,
    val cardSize: IntSize,
    val grabOffset: Offset,
    val pointerRoot: Offset,
    val isLocked: Boolean,
    val ownerName: String?,
    val hoveredCell: CellKey? = null,
    val insertIndex: Int = 0,
    /** Null = accepted; empty string = silently refused (cross-project); non-empty = ownership hint. */
    val refusalHint: String? = null,
)

@Stable
class BoardDragState {
    var boardCoordinates: LayoutCoordinates? = null
    val cardRefs = HashMap<String, CardRef>()
    val cellRefs = HashMap<CellKey, CellRef>()
    var armedKey by mutableStateOf<String?>(null)
    var active by mutableStateOf<ActiveDrag?>(null)

    fun boardRectInRoot(): Rect =
        boardCoordinates?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero

    fun cardAt(rootPos: Offset): CardHit? {
        for (ref in cardRefs.values) {
            if (!ref.coords.isAttached) continue
            val rect = ref.coords.boundsInRoot()
            if (rect.contains(rootPos)) {
                return CardHit(ref.issue, ref.laneId, ref.status, rect)
            }
        }
        return null
    }

    fun cellHit(key: CellKey): CellHit? {
        val ref = cellRefs[key] ?: return null
        if (!ref.coords.isAttached) return null
        return CellHit(ref.lane, ref.status, ref.coords.boundsInRoot(), ref.collapsed)
    }

    fun updateHover(
        pointerRoot: Offset,
        view: Replica,
        me: String,
        cellIssues: Map<CellKey, List<Issue>>,
    ) {
        val cur = active ?: return
        val match = findCellAt(pointerRoot)
        if (match == null) {
            active = cur.copy(
                pointerRoot = pointerRoot,
                hoveredCell = null,
                refusalHint = null,
            )
            return
        }
        val (cellKey, target) = match
        val refusal = when {
            !staysInProject(cur.issue, target.lane.projectId) -> ""
            else -> dropRefusal(view, cur.issue, me, target.status)
        }
        if (refusal != null) {
            active = cur.copy(
                pointerRoot = pointerRoot,
                hoveredCell = cellKey,
                refusalHint = refusal,
            )
            return
        }
        val index = if (target.collapsed) {
            0
        } else {
            val siblings = (cellIssues[cellKey] ?: emptyList()).filterNot { it.key == cur.issue.key }
            computeInsertIndex(siblings, pointerRoot.y)
        }
        active = cur.copy(
            pointerRoot = pointerRoot,
            hoveredCell = cellKey,
            insertIndex = index,
            refusalHint = null,
        )
    }

    private fun findCellAt(rootPos: Offset): Pair<CellKey, CellHit>? {
        var firstLaneId: String? = null
        var singleLane = true
        var horizontalFallback: Pair<CellKey, CellHit>? = null
        for ((key, ref) in cellRefs) {
            if (!ref.coords.isAttached) continue
            if (firstLaneId == null) {
                firstLaneId = ref.lane.id
            } else if (firstLaneId != ref.lane.id) {
                singleLane = false
            }
            val rect = ref.coords.boundsInRoot()
            if (rect.contains(rootPos)) {
                return key to CellHit(ref.lane, ref.status, rect, ref.collapsed)
            }
            if (horizontalFallback == null && rootPos.x >= rect.left && rootPos.x <= rect.right) {
                horizontalFallback = key to CellHit(ref.lane, ref.status, rect, ref.collapsed)
            }
        }
        return if (singleLane) horizontalFallback else null
    }

    private fun computeInsertIndex(siblings: List<Issue>, pointerY: Float): Int {
        if (siblings.isEmpty()) return 0
        var lastVisibleIndex = -1
        for (i in siblings.indices) {
            val ref = cardRefs[siblings[i].key] ?: continue
            if (!ref.coords.isAttached) continue
            val rect = ref.coords.boundsInRoot()
            lastVisibleIndex = i
            if (pointerY < rect.center.y) return i
        }
        return if (lastVisibleIndex >= 0) lastVisibleIndex + 1 else siblings.size
    }
}

/**
 * Kanban board matching `web/src/views/board/Board.tsx`:
 * - Columns by status (`BOARD_COLUMNS`, optional `Canceled`), max width 360 dp, horizontal scroll.
 * - Lanes by `none` / `epic` / `assignee` / `project`.
 * - Long-press drag-and-drop with haptic tick, edge auto-scroll, insertion indicator,
 *   optimistic rank + status + lane PATCH via [onDrop], and agent ownership lock rule.
 */
@Composable
fun ProjectBoard(
    projectId: String?,
    scope: String,
    issues: List<Issue>,
    view: Replica,
    me: String,
    by: Grouping,
    hideEpic: Boolean,
    nowMs: Long,
    doneOpen: Boolean,
    canceledOpen: Boolean,
    isLaneClosed: (String) -> Boolean,
    onToggleDone: () -> Unit,
    onToggleCanceled: () -> Unit,
    onToggleLane: (String) -> Unit,
    onOpenIssue: (String) -> Unit,
    writeRefusedReason: String?,
    onDrop: (issueKey: String, drop: Drop, collapsedDone: Boolean) -> Unit,
    onRefused: (message: String, locked: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
) {
    val c = Zk.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val rowState = rememberLazyListState()
    val hScroll = rememberScrollState()
    val dragState = remember { BoardDragState() }
    val today = remember(nowMs) { LocalDate.now() }
    val marks = remember(view, me) { IssueMarksIndex.build(view, me) }

    val lanes = remember(view, projectId, issues, by, me, canceledOpen) {
        laneDefs(view, projectId, issues, by, me, includeCanceled = canceledOpen)
    }
    val columns = remember(canceledOpen) {
        if (canceledOpen) BOARD_COLUMNS + IssueStatus.Canceled.wire else BOARD_COLUMNS
    }
    val withProject = projectId == null && by != Grouping.Project
    val canceledCount = remember(issues) { issues.count { it.status == IssueStatus.Canceled.wire } }

    // Precompute sorted issues per (lane, status) cell once per data change.
    val cellIssues: Map<CellKey, List<Issue>> = remember(lanes, columns, issues, canceledOpen) {
        val map = HashMap<CellKey, List<Issue>>(lanes.size * columns.size)
        for (lane in lanes) {
            val inLane = issues.filter { (canceledOpen || it.status != IssueStatus.Canceled.wire) && lane.match(it) }
            val byStatus = inLane.groupBy { it.status }
            for (status in columns) {
                map[CellKey(lane.id, status)] = byStatus[status]?.sortedWith(byRank) ?: emptyList()
            }
        }
        map
    }
    val countsByStatus: Map<String, Int> = remember(issues, columns) {
        val grouped = issues.groupingBy { it.status }.eachCount()
        columns.associateWith { grouped[it] ?: 0 }
    }

    // Keep fresh references for pointerInput & auto-scroll coroutines without restarting them.
    val latestView by rememberUpdatedState(view)
    val latestCellIssues by rememberUpdatedState(cellIssues)
    val latestWriteRefused by rememberUpdatedState(writeRefusedReason)
    val latestOnDrop by rememberUpdatedState(onDrop)
    val latestOnRefused by rememberUpdatedState(onRefused)
    val latestOnIssueLongPress by rememberUpdatedState(onIssueLongPress)

    // Smooth edge auto-scroll horizontally while dragging near left/right edges.
    val isDragging = dragState.active != null
    LaunchedEffect(isDragging, by) {
        if (!isDragging) return@LaunchedEffect
        val edgePx = with(density) { EDGE_SCROLL_ZONE.toPx() }
        val maxSpeedPx = with(density) { 10.dp.toPx() }
        while (true) {
            withFrameNanos { }
            val cur = dragState.active ?: break
            val rect = dragState.boardRectInRoot()
            if (rect.width <= 0f) continue
            val dx = when {
                cur.pointerRoot.x < rect.left + edgePx -> -maxSpeedPx
                cur.pointerRoot.x > rect.right - edgePx -> maxSpeedPx
                else -> 0f
            }
            if (dx != 0f) {
                val consumed = if (by == Grouping.None) rowState.scrollBy(dx) else hScroll.scrollBy(dx)
                if (consumed != 0f) {
                    dragState.updateHover(cur.pointerRoot, latestView, me, latestCellIssues)
                }
            }
        }
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                dragState.boardCoordinates = coords
            }
            .pointerInput(me) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitIssueLongPress(down) ?: return@awaitEachGesture
                    val coords = dragState.boardCoordinates?.takeIf { it.isAttached } ?: return@awaitEachGesture
                    val rootPos = coords.localToRoot(longPress.position)
                    val hit = dragState.cardAt(rootPos) ?: return@awaitEachGesture

                    // Haptic tick at the long-press threshold: moving past slop starts the drag,
                    // releasing without moving opens the context menu.
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    dragState.armedKey = hit.issue.key

                    val slop = viewConfiguration.touchSlop
                    var dragStarted = false
                    var offlineDragRefused = false
                    var committed = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            change.consume()

                            if (!change.pressed) {
                                committed = true
                                break
                            }

                            if (offlineDragRefused) continue

                            if (!dragStarted) {
                                val moved = (change.position - longPress.position).getDistance()
                                if (moved > slop) {
                                    dragState.armedKey = null
                                    val offlineMsg = latestWriteRefused
                                    if (offlineMsg != null) {
                                        offlineDragRefused = true
                                        latestOnRefused(offlineMsg, false)
                                        continue
                                    }
                                    dragStarted = true
                                    val nextCoords = dragState.boardCoordinates?.takeIf { it.isAttached } ?: continue
                                    val nextRoot = nextCoords.localToRoot(change.position)
                                    val owner = lockOwner(latestView, hit.issue, me)
                                    dragState.active = ActiveDrag(
                                        issue = hit.issue,
                                        originLaneId = hit.laneId,
                                        originStatus = hit.status,
                                        cardSize = IntSize(hit.rectInRoot.width.roundToInt(), hit.rectInRoot.height.roundToInt()),
                                        grabOffset = rootPos - hit.rectInRoot.topLeft,
                                        pointerRoot = nextRoot,
                                        isLocked = owner != null,
                                        ownerName = owner?.name,
                                    )
                                    dragState.updateHover(nextRoot, latestView, me, latestCellIssues)
                                }
                            } else {
                                val nextCoords = dragState.boardCoordinates?.takeIf { it.isAttached } ?: continue
                                val nextRoot = nextCoords.localToRoot(change.position)
                                dragState.updateHover(nextRoot, latestView, me, latestCellIssues)
                            }
                        }
                    } finally {
                        dragState.armedKey = null
                        if (!committed) dragState.active = null
                    }

                    if (!dragStarted) {
                        if (committed && !offlineDragRefused) {
                            val liveRect = dragState.cardRefs[hit.issue.key]
                                ?.coords
                                ?.takeIf { it.isAttached }
                                ?.boundsInRoot()
                                ?: hit.rectInRoot
                            latestOnIssueLongPress?.invoke(CtxMenuAnchor(hit.issue.key, liveRect, rootPos))
                        }
                        return@awaitEachGesture
                    }

                    val finished = dragState.active
                    dragState.active = null
                    if (!committed || finished == null) return@awaitEachGesture

                    val hoveredKey = finished.hoveredCell ?: return@awaitEachGesture
                    val targetCell = dragState.cellHit(hoveredKey) ?: return@awaitEachGesture

                    // Ownership / lane refusal check.
                    if (finished.refusalHint != null) {
                        if (finished.refusalHint.isNotEmpty() && finished.ownerName != null) {
                            latestOnRefused(ownedMessage(finished.ownerName), true)
                        }
                        return@awaitEachGesture
                    }
                    if (!staysInProject(finished.issue, targetCell.lane.projectId)) return@awaitEachGesture
                    val liveRefusal = dropRefusal(latestView, finished.issue, me, targetCell.status)
                    if (liveRefusal != null) {
                        val liveOwner = lockOwner(latestView, finished.issue, me)
                        if (liveOwner != null) latestOnRefused(ownedMessage(liveOwner.name), true)
                        return@awaitEachGesture
                    }

                    val siblings = if (targetCell.collapsed) {
                        emptyList()
                    } else {
                        (latestCellIssues[hoveredKey] ?: emptyList())
                            .filterNot { it.key == finished.issue.key }
                            .map { it.key }
                    }
                    val placement = neighborsAt(siblings, finished.insertIndex) { k ->
                        latestView.issues[k]?.projectId == finished.issue.projectId
                    }
                    val drop = dropOnto(targetCell.lane, targetCell.status, placement)
                    if (planMove(latestView, finished.issue.key, drop) != null) {
                        latestOnDrop(finished.issue.key, drop, targetCell.collapsed)
                    }
                }
            },
    ) {
        val viewportWidth = maxWidth
        val openColWidth = (viewportWidth - 64.dp).coerceIn(COL_MIN_WIDTH, COL_MAX_WIDTH)
        fun widthFor(status: String): Dp =
            if (status == IssueStatus.Done.wire && !doneOpen) DONE_COLLAPSED_WIDTH else openColWidth

        val totalColumnsWidth = columns.fold(BOARD_PAD * 2) { acc, status -> acc + widthFor(status) } +
            COL_GAP * (columns.size - 1).coerceAtLeast(0)

        if (by == Grouping.None) {
            val lane = lanes.firstOrNull() ?: Lane(id = ALL_LANE, label = "", match = { true })
            val showCanceledChip = canceledCount > 0 && !canceledOpen
            val colBottomPad = pillBottomPadding(if (showCanceledChip) 44.dp else 12.dp)
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = BOARD_PAD),
                horizontalArrangement = Arrangement.spacedBy(COL_GAP),
            ) {
                items(
                    items = columns,
                    key = { it },
                    contentType = { "column" },
                ) { status ->
                    val colWidth = widthFor(status)
                    val key = CellKey(lane.id, status)
                    val colIssues = cellIssues[key] ?: emptyList()
                    val isCollapsedDone = status == IssueStatus.Done.wire && !doneOpen
                    Column(Modifier.width(colWidth).fillMaxHeight()) {
                        BoardColumnHeader(
                            status = status,
                            count = countsByStatus[status] ?: 0,
                            doneOpen = doneOpen,
                            onToggleDone = onToggleDone,
                            onToggleCanceled = onToggleCanceled,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                        UngroupedColumn(
                            lane = lane,
                            status = status,
                            issues = colIssues,
                            collapsedDone = isCollapsedDone,
                            view = view,
                            marks = marks,
                            hideEpic = hideEpic,
                            withProject = withProject,
                            nowMs = nowMs,
                            today = today,
                            bottomPadding = colBottomPad,
                            dragState = dragState,
                            highlightedIssueKey = highlightedIssueKey,
                            onIssueLongPress = onIssueLongPress,
                            onToggleDone = onToggleDone,
                            onOpenIssue = onOpenIssue,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                    }
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll),
            ) {
                // Sticky column header row
                Row(
                    Modifier
                        .width(totalColumnsWidth)
                        .padding(horizontal = BOARD_PAD, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(COL_GAP),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    columns.forEach { status ->
                        BoardColumnHeader(
                            status = status,
                            count = countsByStatus[status] ?: 0,
                            doneOpen = doneOpen,
                            onToggleDone = onToggleDone,
                            onToggleCanceled = onToggleCanceled,
                            modifier = Modifier.width(widthFor(status)),
                        )
                    }
                }
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .width(totalColumnsWidth),
                    contentPadding = pillContentPadding(extraBottom = 12.dp),
                ) {
                    lanes.forEach { lane ->
                        val laneCount = columns.sumOf { (cellIssues[CellKey(lane.id, it)] ?: emptyList()).size }
                        val closed = isLaneClosed(lane.id)
                        item(key = "lane-hdr:${lane.id}", contentType = "lane-hdr") {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                            ) {
                                // Keep lane header pinned to the visible left edge as the board scrolls sideways.
                                ListLaneHeader(
                                    lane = lane,
                                    grouping = by,
                                    view = view,
                                    count = laneCount,
                                    closed = closed,
                                    onToggle = { onToggleLane(lane.id) },
                                    modifier = Modifier
                                        .width(viewportWidth)
                                        .graphicsLayer { translationX = hScroll.value.toFloat() },
                                )
                            }
                        }
                        if (!closed) {
                            item(key = "lane-row:${lane.id}", contentType = "lane-row") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = BOARD_PAD, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(COL_GAP),
                                ) {
                                    columns.forEach { status ->
                                        val colWidth = widthFor(status)
                                        val key = CellKey(lane.id, status)
                                        val colIssues = cellIssues[key] ?: emptyList()
                                        val isCollapsedDone = status == IssueStatus.Done.wire && !doneOpen
                                        LaneCell(
                                            lane = lane,
                                            status = status,
                                            issues = colIssues,
                                            collapsedDone = isCollapsedDone,
                                            view = view,
                                            marks = marks,
                                            hideEpic = hideEpic,
                                            withProject = withProject,
                                            nowMs = nowMs,
                                            today = today,
                                            dragState = dragState,
                                            highlightedIssueKey = highlightedIssueKey,
                                            onIssueLongPress = onIssueLongPress,
                                            onToggleDone = onToggleDone,
                                            onOpenIssue = onOpenIssue,
                                            modifier = Modifier.width(colWidth),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (canceledCount > 0 && !canceledOpen) {
                        item(key = "board-canceled-footer", contentType = "footer") {
                            Box(
                                Modifier
                                    .width(viewportWidth)
                                    .graphicsLayer { translationX = hScroll.value.toFloat() }
                                    .clickable(role = Role.Button, onClick = onToggleCanceled)
                                    .padding(horizontal = BOARD_PAD, vertical = 14.dp),
                            ) {
                                ZkText("Show $canceledCount canceled", style = Zk.type.secondary, color = c.t3)
                            }
                        }
                    }
                }
            }
        }

        // For ungrouped board, show the quiet "Show N canceled" chip cleanly above the bottom pill.
        if (by == Grouping.None && canceledCount > 0 && !canceledOpen) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = BOARD_PAD, bottom = pillBottomPadding())
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.wash)
                    .clickable(role = Role.Button, onClick = onToggleCanceled)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                ZkText("Show $canceledCount canceled", style = Zk.type.caption, color = c.t3)
            }
        }

        // Floating drag ghost overlay
        val activeDrag = dragState.active
        if (activeDrag != null) {
            val boardOrigin = dragState.boardRectInRoot().topLeft
            val localTopLeft = activeDrag.pointerRoot - activeDrag.grabOffset - boardOrigin
            val widthDp = with(density) { activeDrag.cardSize.width.toDp() }
            Column(
                Modifier
                    .offset { IntOffset(localTopLeft.x.roundToInt(), localTopLeft.y.roundToInt()) }
                    .width(widthDp)
                    .graphicsLayer {
                        rotationZ = 1.5f
                        scaleX = 1.02f
                        scaleY = 1.02f
                    },
            ) {
                BoardCard(
                    issue = activeDrag.issue,
                    view = view,
                    marks = marks,
                    hideEpic = hideEpic,
                    withProject = withProject,
                    nowMs = nowMs,
                    today = today,
                    lifted = true,
                    showLock = activeDrag.isLocked,
                    onClick = null,
                )
                val hint = activeDrag.refusalHint?.takeIf { it.isNotEmpty() }
                if (hint != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.ink)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ZkIcon(ZkIcons.Lock, tint = c.onInk, size = 12.dp)
                        ZkText(hint, style = Zk.type.caption, color = c.onInk, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardColumnHeader(
    status: String,
    count: Int,
    doneOpen: Boolean,
    onToggleDone: () -> Unit,
    onToggleCanceled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val label = STATUS_LABEL[status] ?: status
    val isDone = status == IssueStatus.Done.wire
    val isCanceled = status == IssueStatus.Canceled.wire
    val toggle: (() -> Unit)? = when {
        isDone -> onToggleDone
        isCanceled -> onToggleCanceled
        else -> null
    }

    Row(
        modifier
            .height(40.dp)
            .then(
                if (toggle != null) {
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = toggle)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        StatusGlyph(issueStatusOf(status), size = 15.dp)
        ZkText(
            text = label,
            modifier = Modifier.semantics { heading() },
            style = Zk.type.label,
            color = c.t1,
        )
        ZkText(text = "$count", style = Zk.type.secondary, color = c.t3)
        if (isDone) {
            ZkIcon(
                icon = if (doneOpen) ZkIcons.ChevronRight else ZkIcons.ChevronDown,
                tint = c.t3,
                size = 14.dp,
            )
        } else if (isCanceled) {
            ZkIcon(icon = ZkIcons.ChevronRight, tint = c.t3, size = 14.dp)
        }
    }
}

@Composable
private fun UngroupedColumn(
    lane: Lane,
    status: String,
    issues: List<Issue>,
    collapsedDone: Boolean,
    view: Replica,
    marks: IssueMarksIndex,
    hideEpic: Boolean,
    withProject: Boolean,
    nowMs: Long,
    today: LocalDate,
    bottomPadding: Dp,
    dragState: BoardDragState,
    highlightedIssueKey: String?,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)?,
    onToggleDone: () -> Unit,
    onOpenIssue: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cellKey = CellKey(lane.id, status)
    DisposableEffect(cellKey) {
        onDispose { dragState.cellRefs.remove(cellKey) }
    }

    val active = dragState.active
    val isHovered = active?.hoveredCell == cellKey
    val isRefused = isHovered && active.refusalHint != null
    val isAccepted = isHovered && active.refusalHint == null
    val cellBg = cellHighlightColor(isAccepted = isAccepted, isRefused = isRefused)

    val containerMod = modifier
        .clip(RoundedCornerShape(14.dp))
        .background(cellBg)
        .onPlaced { coords ->
            dragState.cellRefs[cellKey] = CellRef(
                lane = lane,
                status = status,
                collapsed = collapsedDone,
                coords = coords,
            )
        }

    if (collapsedDone) {
        Box(containerMod.padding(top = 4.dp, bottom = 12.dp, start = 4.dp, end = 4.dp)) {
            if (issues.isNotEmpty()) {
                DoneSummaryTile(issues = issues, nowMs = nowMs, onClick = onToggleDone)
            }
        }
        return
    }

    val visibleIssues = remember(issues, active?.issue?.key) {
        issues
    }
    val nonDraggedKeys = remember(issues, active?.issue?.key) {
        val draggingKey = active?.issue?.key
        if (draggingKey == null) issues else issues.filterNot { it.key == draggingKey }
    }
    val showGapIndex = if (isAccepted) active.insertIndex.coerceIn(0, nonDraggedKeys.size) else -1

    LazyColumn(
        modifier = containerMod,
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding, start = 4.dp, end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showGapIndex == 0 && nonDraggedKeys.isEmpty()) {
            item(key = "gap-empty:$status", contentType = "gap") {
                DropIndicatorLine()
            }
        }
        itemsIndexed(
            items = visibleIssues,
            key = { _, item -> item.key },
            contentType = { _, _ -> "kcard" },
        ) { _, item ->
            val isSource = active?.issue?.key == item.key
            val nonDraggedPos = if (showGapIndex >= 0 && !isSource) {
                nonDraggedKeys.indexOfFirst { it.key == item.key }
            } else {
                -1
            }
            val showGapAbove = showGapIndex >= 0 && nonDraggedPos == showGapIndex
            if (showGapAbove) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DropIndicatorLine()
                    if (isSource) {
                        DraggedPlaceholder(height = with(LocalDensity.current) { active.cardSize.height.toDp() })
                    } else {
                        TrackedBoardCard(
                            issue = item,
                            laneId = lane.id,
                            status = status,
                            view = view,
                            marks = marks,
                            hideEpic = hideEpic,
                            withProject = withProject,
                            nowMs = nowMs,
                            today = today,
                            dragState = dragState,
                            highlighted = dragState.armedKey == item.key || highlightedIssueKey == item.key,
                            armed = dragState.armedKey == item.key,
                            onLongPress = onIssueLongPress,
                            onClick = { onOpenIssue(item.key) },
                        )
                    }
                }
            } else if (isSource) {
                DraggedPlaceholder(height = with(LocalDensity.current) { active.cardSize.height.toDp() })
            } else {
                TrackedBoardCard(
                    issue = item,
                    laneId = lane.id,
                    status = status,
                    view = view,
                    marks = marks,
                    hideEpic = hideEpic,
                    withProject = withProject,
                    nowMs = nowMs,
                    today = today,
                    dragState = dragState,
                    highlighted = dragState.armedKey == item.key || highlightedIssueKey == item.key,
                    armed = dragState.armedKey == item.key,
                    onLongPress = onIssueLongPress,
                    onClick = { onOpenIssue(item.key) },
                )
            }
        }
        if (showGapIndex == nonDraggedKeys.size && nonDraggedKeys.isNotEmpty()) {
            item(key = "gap-end:$status", contentType = "gap") {
                DropIndicatorLine()
            }
        }
    }
}

@Composable
private fun LaneCell(
    lane: Lane,
    status: String,
    issues: List<Issue>,
    collapsedDone: Boolean,
    view: Replica,
    marks: IssueMarksIndex,
    hideEpic: Boolean,
    withProject: Boolean,
    nowMs: Long,
    today: LocalDate,
    dragState: BoardDragState,
    highlightedIssueKey: String?,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)?,
    onToggleDone: () -> Unit,
    onOpenIssue: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cellKey = CellKey(lane.id, status)
    DisposableEffect(cellKey) {
        onDispose { dragState.cellRefs.remove(cellKey) }
    }

    val active = dragState.active
    val isHovered = active?.hoveredCell == cellKey
    val isRefused = isHovered && active.refusalHint != null
    val isAccepted = isHovered && active.refusalHint == null
    val cellBg = cellHighlightColor(isAccepted = isAccepted, isRefused = isRefused)

    val containerMod = modifier
        .heightIn(min = 64.dp)
        .clip(RoundedCornerShape(14.dp))
        .background(cellBg)
        .onPlaced { coords ->
            dragState.cellRefs[cellKey] = CellRef(
                lane = lane,
                status = status,
                collapsed = collapsedDone,
                coords = coords,
            )
        }
        .padding(4.dp)

    if (collapsedDone) {
        Box(containerMod) {
            if (issues.isNotEmpty()) {
                DoneSummaryTile(issues = issues, nowMs = nowMs, onClick = onToggleDone)
            }
        }
        return
    }

    val nonDragged = issues.filterNot { it.key == active?.issue?.key }
    val showGapIndex = if (isAccepted) active.insertIndex.coerceIn(0, nonDragged.size) else -1

    Column(containerMod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showGapIndex == 0 && nonDragged.isEmpty()) {
            DropIndicatorLine()
        }
        var nonDraggedIdx = 0
        for (item in issues) {
            val isSource = active?.issue?.key == item.key
            if (!isSource) {
                if (showGapIndex == nonDraggedIdx) {
                    DropIndicatorLine()
                }
                TrackedBoardCard(
                    issue = item,
                    laneId = lane.id,
                    status = status,
                    view = view,
                    marks = marks,
                    hideEpic = hideEpic,
                    withProject = withProject,
                    nowMs = nowMs,
                    today = today,
                    dragState = dragState,
                    highlighted = dragState.armedKey == item.key || highlightedIssueKey == item.key,
                    armed = dragState.armedKey == item.key,
                    onLongPress = onIssueLongPress,
                    onClick = { onOpenIssue(item.key) },
                )
                nonDraggedIdx++
            } else {
                DraggedPlaceholder(height = with(LocalDensity.current) { active.cardSize.height.toDp() })
            }
        }
        if (showGapIndex == nonDragged.size && nonDragged.isNotEmpty()) {
            DropIndicatorLine()
        }
    }
}

@Composable
private fun cellHighlightColor(isAccepted: Boolean, isRefused: Boolean): androidx.compose.ui.graphics.Color {
    val c = Zk.colors
    return when {
        isRefused -> c.wash.copy(alpha = 0.65f)
        isAccepted -> c.hover
        else -> c.wash.copy(alpha = 0.42f)
    }
}

@Composable
private fun DoneSummaryTile(issues: List<Issue>, nowMs: Long, onClick: () -> Unit) {
    val c = Zk.colors
    val recent = remember(issues, nowMs) { doneRecent(issues, nowMs) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ZkText("${issues.size} done", style = Zk.type.secondary, color = c.t2)
        if (recent > 0) {
            ZkText("$recent in the last 24h", style = Zk.type.caption, color = c.t3)
        }
    }
}

@Composable
private fun DropIndicatorLine() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape)
            .background(Zk.colors.ink),
    )
}

@Composable
private fun DraggedPlaceholder(height: Dp) {
    val lineColor = Zk.colors.line2
    Canvas(Modifier.fillMaxWidth().height(height.coerceAtLeast(64.dp))) {
        val stroke = 1.2.dp.toPx()
        val r = CARD_RADIUS.toPx()
        drawRoundRect(
            color = lineColor,
            cornerRadius = CornerRadius(r, r),
            style = Stroke(
                width = stroke,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            ),
        )
    }
}

@Composable
private fun TrackedBoardCard(
    issue: Issue,
    laneId: String,
    status: String,
    view: Replica,
    marks: IssueMarksIndex,
    hideEpic: Boolean,
    withProject: Boolean,
    nowMs: Long,
    today: LocalDate,
    dragState: BoardDragState,
    highlighted: Boolean,
    armed: Boolean,
    onLongPress: ((CtxMenuAnchor) -> Unit)?,
    onClick: () -> Unit,
) {
    DisposableEffect(issue.key) {
        onDispose { dragState.cardRefs.remove(issue.key) }
    }
    val semanticsMod = if (onLongPress != null) {
        Modifier.semantics {
            onLongClick(label = "Issue actions") {
                val rect = dragState.cardRefs[issue.key]
                    ?.coords
                    ?.takeIf { it.isAttached }
                    ?.boundsInRoot()
                    ?: return@onLongClick false
                onLongPress(CtxMenuAnchor(issue.key, rect, rect.center))
                true
            }
        }
    } else {
        Modifier
    }
    BoardCard(
        issue = issue,
        view = view,
        marks = marks,
        hideEpic = hideEpic,
        withProject = withProject,
        nowMs = nowMs,
        today = today,
        lifted = false,
        showLock = false,
        onClick = onClick,
        highlighted = highlighted,
        armed = armed,
        modifier = semanticsMod.onPlaced { coords ->
            dragState.cardRefs[issue.key] = CardRef(
                issue = issue,
                laneId = laneId,
                status = status,
                coords = coords,
            )
        },
    )
}

/**
 * Board card with Linear's soft lift and Zirkular monochrome metadata:
 * key (+ project icon on multi-project views), parent crumb, assignee avatar + active claim dot,
 * status glyph + title, and quiet meta chips (sub-issue progress, blockers, PRs, paused, waiting,
 * epic, due date, labels).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoardCard(
    issue: Issue,
    view: Replica,
    marks: IssueMarksIndex,
    hideEpic: Boolean,
    withProject: Boolean,
    nowMs: Long,
    today: LocalDate,
    lifted: Boolean,
    showLock: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    armed: Boolean = false,
) {
    val c = Zk.colors
    val shape = CARD_SHAPE
    val status = issueStatusOf(issue.status)
    val assignee = issue.assigneeId?.let { view.members[it] }
    val hasActiveClaim = activeClaim(issue, nowMs) != null
    val isPaused = !issue.pausedBy.isNullOrEmpty()
    val waiting = marks.waitingByIssue[issue.key]
    val epic = if (!hideEpic) issue.epicId?.let { view.epics[it] } else null
    val parentTitle = marks.parentTitleByChild[issue.key]
    val subProgress = marks.subProgressByParent[issue.key]
    val isBlocked = issue.key in marks.hasOpenBlockers
    val prCount = issue.pullRequests.size

    val hasMeta = isPaused || waiting != null || epic != null || !issue.dueDate.isNullOrEmpty() ||
        issue.labels.isNotEmpty() || subProgress != null || isBlocked || prCount > 0

    val borderColor = when {
        highlighted -> c.t3
        c.isDark -> c.edge
        else -> c.line2
    }
    val borderWidth = if (highlighted) 1.5.dp else 1.dp
    val surfaceMod = if (lifted) {
        Modifier
            .zkFloating(shape, lift = ZkLift.Card, color = c.surface)
            .then(if (!c.isDark) Modifier.border(1.dp, c.line, shape) else Modifier)
    } else {
        Modifier
            .then(
                if (armed) {
                    Modifier.graphicsLayer {
                        scaleX = 1.015f
                        scaleY = 1.015f
                    }
                } else {
                    Modifier
                },
            )
            .shadow(
                elevation = if (c.isDark) 0.dp else if (highlighted) 4.dp else 2.dp,
                shape = shape,
                clip = false,
                ambientColor = c.shadow,
                spotColor = c.shadow,
            )
            .clip(shape)
            .background(if (highlighted) c.hover else c.surface)
            .border(borderWidth, borderColor, shape)
    }

    Column(
        modifier
            .fillMaxWidth()
            .then(surfaceMod)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // Top row: project icon + key + parent crumb | lock? + assignee avatar + claim dot
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (withProject) {
                ZkProjectIcon(project = view.projects[issue.projectId], size = 13.dp, tint = c.t3)
            }
            ZkText(issue.key, style = Zk.type.mono, color = c.t3)
            if (parentTitle != null) {
                ZkText("› $parentTitle", Modifier.weight(1f, fill = false), style = Zk.type.caption, color = c.t4)
            }
            Spacer(Modifier.weight(1f))
            if (showLock) {
                ZkIcon(ZkIcons.Lock, tint = c.t3, size = 13.dp, contentDescription = "Agent-owned")
            }
            IssueAvatarWithClaim(
                member = assignee,
                hasActiveClaim = hasActiveClaim,
                cutoutColor = c.surface,
                size = 22.dp,
            )
        }

        Spacer(Modifier.height(7.dp))

        // Main row: status glyph + title (up to 3 lines)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.padding(top = 3.dp)) {
                StatusGlyph(status, size = 15.dp)
            }
            ZkText(
                text = issue.title,
                modifier = Modifier.weight(1f),
                style = Zk.type.bodyStrong,
                color = c.t1,
                maxLines = 3,
            )
        }

        if (hasMeta) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (subProgress != null) {
                    CardMetaPill(
                        text = "${subProgress.done}/${subProgress.total}",
                        icon = ZkIcons.CircleDot,
                    )
                }
                if (isBlocked) {
                    CardMetaPill(
                        text = null,
                        icon = ZkIcons.Ban,
                        contentDescription = "Blocked",
                    )
                }
                if (prCount > 0) {
                    CardMetaPill(
                        text = "$prCount",
                        icon = ZkIcons.GitCompare,
                    )
                }
                if (isPaused) {
                    PausedMark(compact = false)
                }
                if (waiting != null) {
                    WaitingMark(waiting, view.members[waiting.who]?.short, compact = false)
                }
                if (epic != null) {
                    CardMetaPill(
                        text = if (epic.archived) "${epic.name} (archived)" else epic.name,
                        icon = ZkIcons.Layers,
                    )
                }
                if (!issue.dueDate.isNullOrEmpty()) {
                    val overdue = isDueOverdue(issue.dueDate, issue.status, today)
                    val closed = isClosedStatus(issue.status)
                    CardMetaPill(
                        text = formatDueLabel(issue.dueDate, today),
                        icon = ZkIcons.Calendar,
                        strong = overdue,
                        muted = closed,
                    )
                }
                issue.labels.forEach { label ->
                    CardLabelPill(label)
                }
            }
        }
    }
}

@Composable
private fun CardMetaPill(
    text: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    strong: Boolean = false,
    muted: Boolean = false,
    contentDescription: String? = null,
) {
    val c = Zk.colors
    val shape = META_PILL_SHAPE
    val fg = when {
        strong -> c.t1
        muted -> c.t4
        else -> c.t2
    }
    Row(
        Modifier
            .clip(shape)
            .border(1.dp, c.line2, shape)
            .padding(horizontal = 7.dp, vertical = 2.dp)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ZkIcon(icon, tint = if (strong) c.t1 else c.t3, size = 12.dp)
        if (text != null) {
            ZkText(
                text = text,
                style = if (strong) Zk.type.caption.copy(fontWeight = FontWeight.Medium) else Zk.type.caption,
                color = fg,
            )
        }
    }
}

@Composable
private fun CardLabelPill(label: String) {
    val c = Zk.colors
    val shape = META_PILL_SHAPE
    Row(
        Modifier
            .clip(shape)
            .border(1.dp, c.line2, shape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(c.t3))
        ZkText(label, style = Zk.type.caption, color = c.t2)
    }
}
