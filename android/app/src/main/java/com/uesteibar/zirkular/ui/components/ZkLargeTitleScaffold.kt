package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val LARGE_TITLE_KEY = "__zk_large_title__"
private const val PINNED_CONTROLS_KEY = "__zk_pinned_controls__"
private const val LARGE_TITLE_TYPE = "__zk_large_title_type__"
private const val PINNED_CONTROLS_TYPE = "__zk_pinned_controls_type__"

/**
 * Normalized 0..1 collapse progress for item 0 (the large title item) of a [LazyColumn].
 * Returns 1f as soon as item 0 scrolls completely off the top (`firstVisibleItemIndex > 0`).
 */
internal fun largeTitleCollapseProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    headerHeightPx: Int,
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    if (headerHeightPx <= 0 || firstVisibleItemScrollOffset <= 0) return 0f
    return (firstVisibleItemScrollOffset.toFloat() / headerHeightPx.toFloat()).coerceIn(0f, 1f)
}

/** Alpha of the compact title in the top bar: fades in as the large title passes under the bar. */
internal fun compactTitleAlpha(progress: Float): Float =
    ((progress - 0.55f) / 0.37f).coerceIn(0f, 1f)

/** Alpha of the large title in item 0: fades gently as it passes under the top bar. */
internal fun largeTitleAlpha(progress: Float): Float =
    (1f - ((progress - 0.35f) / 0.55f).coerceIn(0f, 1f))

/** Alpha of the opaque top-bar backdrop on root inline-title screens as item 0 scrolls away. */
internal fun inlineTopBarBackdropAlpha(progress: Float): Float =
    ((progress - 0.25f) / 0.40f).coerceIn(0f, 1f)

private fun actionsEndClearance(actionCount: Int): Dp = when {
    actionCount <= 0 -> 0.dp
    actionCount == 1 -> ZkDimens.control + 12.dp
    else -> (actionCount * 40 + 16).dp
}

/**
 * Linear-style large-title scroll scaffold: one continuous [LazyColumn] where the large title
 * scrolls naturally with the content, a compact title fades into the top bar as the large title
 * passes under it (no jump, no content resize, zero per-frame recomposition), and optional
 * [pinnedControls] stay pinned beneath the top bar while the list scrolls underneath.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ZkLargeTitleScaffold(
    compactTitle: @Composable RowScope.() -> Unit,
    largeTitle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: List<ZkAction> = emptyList(),
    topBarOverlay: (@Composable BoxScope.() -> Unit)? = null,
    pinnedControls: (@Composable () -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: LazyListScope.() -> Unit,
) {
    val c = Zk.colors
    val density = LocalDensity.current
    val hairlineDp = with(density) { 1f.toDp() }
    val compactRisePx = with(density) { 3.dp.toPx() }
    val pinnedScrollThresholdPx = with(density) { 48.dp.toPx().toInt() }
    var headerHeightPx by remember { mutableIntStateOf(0) }

    // 1) Pushed screens (onBack != null): fixed top bar above the single LazyColumn; largeTitle
    //    is item 0 and scrolls up under the top bar; pinnedControls is a stickyHeader flush under it.
    if (onBack != null) {
        Column(modifier.fillMaxSize().background(c.bg)) {
            Box(Modifier.fillMaxWidth().zIndex(1f).background(c.bg)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = ZkDimens.page)
                        .padding(top = 8.dp, bottom = 8.dp)
                        .height(ZkDimens.control),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkIconButton(ZkIcons.ChevronLeft, "Back", onBack, iconSize = 22.dp)
                    Spacer(Modifier.width(12.dp))
                    Row(
                        Modifier
                            .weight(1f)
                            .graphicsLayer {
                                val p = largeTitleCollapseProgress(
                                    listState.firstVisibleItemIndex,
                                    listState.firstVisibleItemScrollOffset,
                                    headerHeightPx,
                                )
                                val a = compactTitleAlpha(p)
                                alpha = a
                                translationY = (1f - a) * compactRisePx
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        content = compactTitle,
                    )
                    if (actions.isNotEmpty()) {
                        Spacer(Modifier.width(12.dp))
                        ZkIconCluster(actions)
                    }
                }
                if (pinnedControls == null) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(hairlineDp)
                            .graphicsLayer {
                                val p = largeTitleCollapseProgress(
                                    listState.firstVisibleItemIndex,
                                    listState.firstVisibleItemScrollOffset,
                                    headerHeightPx,
                                )
                                alpha = compactTitleAlpha(p)
                            }
                            .background(c.line),
                    )
                }
                if (topBarOverlay != null) {
                    topBarOverlay()
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = contentPadding,
            ) {
                item(key = LARGE_TITLE_KEY, contentType = LARGE_TITLE_TYPE) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { headerHeightPx = it.height }
                            .graphicsLayer {
                                val p = largeTitleCollapseProgress(
                                    listState.firstVisibleItemIndex,
                                    listState.firstVisibleItemScrollOffset,
                                    headerHeightPx,
                                )
                                alpha = largeTitleAlpha(p)
                            },
                    ) {
                        largeTitle()
                    }
                }
                if (pinnedControls != null) {
                    stickyHeader(key = PINNED_CONTROLS_KEY, contentType = PINNED_CONTROLS_TYPE) {
                        Column(Modifier.fillMaxWidth().background(c.bg)) {
                            pinnedControls()
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(hairlineDp)
                                    .graphicsLayer {
                                        val p = largeTitleCollapseProgress(
                                            listState.firstVisibleItemIndex,
                                            listState.firstVisibleItemScrollOffset,
                                            headerHeightPx,
                                        )
                                        alpha = compactTitleAlpha(p)
                                    }
                                    .background(c.line),
                            )
                        }
                    }
                }
                content()
            }
        }
        return
    }

    // 2) Root screens WITH pinnedControls (e.g. Inbox): title sits inline with actions in the top
    //    bar and cross-fades calmly to compact style as the list scrolls beneath pinnedControls.
    if (pinnedControls != null) {
        Column(modifier.fillMaxSize().background(c.bg)) {
            Box(Modifier.fillMaxWidth().zIndex(1f).background(c.bg)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = ZkDimens.page)
                        .padding(top = 8.dp, bottom = 8.dp)
                        .height(ZkDimens.control),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        Box(
                            Modifier.graphicsLayer {
                                val p = largeTitleCollapseProgress(
                                    listState.firstVisibleItemIndex,
                                    listState.firstVisibleItemScrollOffset,
                                    pinnedScrollThresholdPx,
                                )
                                alpha = largeTitleAlpha(p)
                            },
                        ) {
                            largeTitle()
                        }
                        Row(
                            Modifier.graphicsLayer {
                                val p = largeTitleCollapseProgress(
                                    listState.firstVisibleItemIndex,
                                    listState.firstVisibleItemScrollOffset,
                                    pinnedScrollThresholdPx,
                                )
                                val a = compactTitleAlpha(p)
                                alpha = a
                                translationY = (1f - a) * compactRisePx
                            },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            content = compactTitle,
                        )
                    }
                    if (actions.isNotEmpty()) {
                        Spacer(Modifier.width(12.dp))
                        ZkIconCluster(actions)
                    }
                }
                if (topBarOverlay != null) {
                    topBarOverlay()
                }
            }

            Column(Modifier.fillMaxWidth().background(c.bg)) {
                pinnedControls()
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(hairlineDp)
                        .graphicsLayer {
                            val p = largeTitleCollapseProgress(
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset,
                                pinnedScrollThresholdPx,
                            )
                            alpha = compactTitleAlpha(p)
                        }
                        .background(c.line),
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = contentPadding,
                content = content,
            )
        }
        return
    }

    // 3) Root screens WITHOUT pinnedControls (My issues, Projects, Members): largeTitle is item 0
    //    aligned with the floating action cluster (matching Linear f010.png); it scrolls up with
    //    the single LazyColumn while the opaque top bar and compact title fade in smoothly.
    val topBarHeight = ZkDimens.control + 16.dp
    Box(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = LARGE_TITLE_KEY, contentType = LARGE_TITLE_TYPE) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = topBarHeight)
                        .onSizeChanged { headerHeightPx = it.height }
                        .graphicsLayer {
                            val p = largeTitleCollapseProgress(
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset,
                                headerHeightPx,
                            )
                            alpha = largeTitleAlpha(p)
                        }
                        .padding(
                            start = ZkDimens.page,
                            end = ZkDimens.page + actionsEndClearance(actions.size),
                            top = 8.dp,
                            bottom = 8.dp,
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    largeTitle()
                }
            }
            content()
        }

        // Top bar overlay: opaque backdrop + compact title + hairline fade in as item 0 scrolls up;
        // the floating action cluster remains visible and interactive at all scroll positions.
        Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(topBarHeight)
                    .graphicsLayer {
                        val p = largeTitleCollapseProgress(
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset,
                            headerHeightPx,
                        )
                        alpha = inlineTopBarBackdropAlpha(p)
                    }
                    .background(c.bg),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZkDimens.page)
                    .padding(top = 8.dp, bottom = 8.dp)
                    .height(ZkDimens.control),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .graphicsLayer {
                            val p = largeTitleCollapseProgress(
                                listState.firstVisibleItemIndex,
                                listState.firstVisibleItemScrollOffset,
                                headerHeightPx,
                            )
                            val a = compactTitleAlpha(p)
                            alpha = a
                            translationY = (1f - a) * compactRisePx
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = compactTitle,
                )
                if (actions.isNotEmpty()) {
                    Spacer(Modifier.width(12.dp))
                    ZkIconCluster(actions)
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(hairlineDp)
                    .graphicsLayer {
                        val p = largeTitleCollapseProgress(
                            listState.firstVisibleItemIndex,
                            listState.firstVisibleItemScrollOffset,
                            headerHeightPx,
                        )
                        alpha = compactTitleAlpha(p)
                    }
                    .background(c.line),
            )
            if (topBarOverlay != null) {
                topBarOverlay()
            }
        }
    }
}

/** Convenience overload for root/pushed screens with a plain text title (My issues, Projects, Members, Inbox). */
@Composable
fun ZkLargeTitleScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: List<ZkAction> = emptyList(),
    topBarOverlay: (@Composable BoxScope.() -> Unit)? = null,
    pinnedControls: (@Composable () -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: LazyListScope.() -> Unit,
) {
    ZkLargeTitleScaffold(
        compactTitle = {
            ZkText(title, style = Zk.type.heading, color = Zk.colors.t1, maxLines = 1)
        },
        largeTitle = {
            ZkText(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = Zk.type.title,
                color = Zk.colors.t1,
                maxLines = 1,
            )
        },
        modifier = modifier,
        onBack = onBack,
        actions = actions,
        topBarOverlay = topBarOverlay,
        pinnedControls = pinnedControls,
        listState = listState,
        contentPadding = contentPadding,
        content = content,
    )
}
