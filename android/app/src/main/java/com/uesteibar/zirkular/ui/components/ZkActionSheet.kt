package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating

/**
 * A floating bottom action sheet used when an anchored [ZkPopoverMenu] does not have room
 * above or below its anchor. Shows an optional single-line header ([kicker] + [title]) and
 * a scrollable list of [ZkPopoverItem] / [ZkPopoverDivider] rows. A [footer] stays in view under it.
 */
@Composable
fun ZkActionSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    kicker: String? = null,
    title: String? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) = BottomCard(visible, onDismiss, modifier, kicker, title) {
    Column(
        Modifier
            .weight(1f, fill = false)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
        content = content,
    )
    footer?.invoke(this)
}

/** The same card for a list that can be long: only the rows on screen are drawn. */
@Composable
fun ZkListSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) = BottomCard(visible, onDismiss, modifier, kicker = null, title) {
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 6.dp), content = content)
}

@Composable
private fun BottomCard(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier,
    kicker: String?,
    title: String?,
    body: @Composable ColumnScope.() -> Unit,
) {
    ZkOverlay(visible, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f) else tween(160) },
            label = "action_sheet",
        ) { if (it) 1f else 0f }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p }
                    .background(c.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(12.dp)
                    .graphicsLayer {
                        alpha = p
                        translationY = (1f - p) * 28.dp.toPx()
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = ZkLift.Card, color = c.sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                if (kicker != null || title != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (kicker != null) {
                            ZkText(kicker, style = Zk.type.mono, color = c.t3)
                        }
                        if (title != null) {
                            ZkText(title, Modifier.weight(1f), style = Zk.type.bodyStrong, color = c.t1, maxLines = 1)
                        }
                    }
                    ZkDivider()
                }
                body()
            }
        }
    }
}
