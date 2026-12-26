package com.uesteibar.zirkular.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The frame of a full-height sheet, like Linear's new-issue sheet: it slides up from the
 * bottom to just below the status bar over a scrim, with [header] (see [ZkSheetHeader]) on
 * top, [content] in the middle and [footer] (a [ZkChipTray]) above the keyboard; with no footer the content runs
 * down to the keyboard. Drag the header down, tap the scrim or go back to close it; back follows the gesture.
 */
@Composable
fun ZkSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    footer: (@Composable () -> Unit)? = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    ZkOverlay(visible, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f) else tween(200) },
            label = "sheet",
        ) { if (it) 1f else 0f }
        val scope = rememberCoroutineScope()
        val drag = remember { Animatable(0f) }
        var back by remember { mutableFloatStateOf(0f) }
        val dismissDistance = with(LocalDensity.current) { 120.dp.toPx() }

        PredictiveBackHandler(enabled = visible) { events ->
            try {
                events.collect { back = it.progress }
                onDismiss()
            } catch (e: CancellationException) {
                back = 0f
                throw e
            }
        }

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p * (1f - back * 0.5f) }
                    .background(c.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                modifier
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = if (isRoomShort()) 0.dp else 8.dp)
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = (1f - p) * size.height + drag.value + back * 24.dp.toPx()
                        val s = 1f - back * 0.05f
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .clip(RoundedCornerShape(topStart = ZkDimens.cardRadius, topEnd = ZkDimens.cardRadius))
                    .background(c.sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                Box(
                    Modifier.draggable(
                        rememberDraggableState { delta -> scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) } },
                        Orientation.Vertical,
                        onDragStopped = { velocity ->
                            if (drag.value > dismissDistance || velocity > 1800f) onDismiss() else drag.animateTo(0f, spring(stiffness = 600f))
                        },
                    ),
                ) { header() }
                Column(Modifier.weight(1f).fillMaxWidth(), content = content)
                Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars).imePadding().padding(if (footer != null) 12.dp else 0.dp)) {
                    footer?.invoke()
                }
            }
        }
    }
}

/** A sheet's header: a round close button, something in the middle (a chip), an action at the end. */
@Composable
fun ZkSheetHeader(onClose: () -> Unit, center: @Composable () -> Unit = {}, action: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (isRoomShort()) 4.dp else 12.dp)) {
        ZkIconButton(ZkIcons.X, "Close", onClose, Modifier.align(Alignment.CenterStart), size = 40.dp, iconSize = 18.dp)
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 52.dp),
            contentAlignment = Alignment.Center,
        ) { center() }
        Box(Modifier.align(Alignment.CenterEnd)) { action() }
    }
}

/** The round send button of a sheet, grey until there is something to send. */
@Composable
fun ZkSendButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier, label: String = "Create") {
    val c = Zk.colors
    Box(
        modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (enabled) c.ink else c.sel)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(ZkIcons.ArrowUp, tint = if (enabled) c.onInk else c.t4, size = 18.dp)
    }
}

/** A row of the sheet body, for the title and description that the editor will fill. */
@Composable
fun ZkSheetBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = ZkDimens.page, vertical = if (isRoomShort()) 0.dp else 4.dp), content = content)
}
