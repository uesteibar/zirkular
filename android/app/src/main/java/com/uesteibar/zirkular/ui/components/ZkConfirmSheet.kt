package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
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

private const val MESSAGE_LINES = 6

/**
 * A small card at the bottom of the screen that asks one thing: [title], an optional
 * [message], then [dismissLabel] beside [confirmLabel] (ink). Without [confirmLabel] it only
 * tells something, with one button. [warnings] say what the reader loses, and [problem] why the
 * last try did not work. A tap on the scrim or back dismisses, unless [busy].
 */
@Composable
fun ZkConfirmSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    confirmLabel: String? = null,
    onConfirm: () -> Unit = {},
    dismissLabel: String = "Cancel",
    busy: Boolean = false,
    warnings: List<String> = emptyList(),
    problem: String? = null,
    enabled: Boolean = true,
    /** What a plain [message] cannot say (facts with icons). It scrolls when the sheet would outgrow the screen. */
    body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val dismiss = { if (!busy) onDismiss() }
    ZkOverlay(visible, dismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f) else tween(160) },
            label = "confirm",
        ) { if (it) 1f else 0f }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p }
                    .background(c.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = dismiss),
            )
            Column(
                modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(12.dp)
                    .graphicsLayer {
                        alpha = p
                        translationY = (1f - p) * 24.dp.toPx()
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = ZkLift.Card)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
            ) {
                ZkText(title, style = Zk.type.heading, maxLines = 3)
                if (message != null) {
                    Spacer(Modifier.height(6.dp))
                    ZkText(message, style = Zk.type.secondary, color = c.t3, maxLines = MESSAGE_LINES)
                }
                if (body != null) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = body)
                }
                (warnings + listOfNotNull(problem)).forEach {
                    Spacer(Modifier.height(10.dp))
                    ZkText(it, style = Zk.type.secondary, maxLines = MESSAGE_LINES)
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ZkButton(dismissLabel, onClick = dismiss, modifier = Modifier.weight(1f), kind = ZkButtonKind.Secondary, enabled = !busy)
                    if (confirmLabel != null) {
                        ZkButton(confirmLabel, onClick = onConfirm, modifier = Modifier.weight(1f), enabled = enabled, busy = busy)
                    }
                }
            }
        }
    }
}
