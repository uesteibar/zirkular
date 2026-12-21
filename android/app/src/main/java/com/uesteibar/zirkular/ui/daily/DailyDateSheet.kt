package com.uesteibar.zirkular.ui.daily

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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkOverlay
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating
import java.time.LocalDate

/**
 * Monochrome floating bottom sheet for quick due-date changes on swipe-left:
 * Today, Tomorrow, Next Monday, Pick date… (existing date picker), No due date.
 */
@Composable
fun DailyDateSheet(
    issue: Issue?,
    today: LocalDate,
    writeRefusedReason: String?,
    onPickDate: (String?) -> Unit,
    onOpenFullPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    var shown by remember { mutableStateOf(issue) }
    if (issue != null) shown = issue
    val active = shown

    ZkOverlay(issue != null, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f) else tween(160) },
            label = "daily_date_sheet",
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
                Modifier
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
                if (active != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ZkText(active.key, style = Zk.type.mono, color = c.t3)
                        ZkText(active.title, Modifier.weight(1f), style = Zk.type.bodyStrong, color = c.t1, maxLines = 1)
                    }
                    ZkDivider()
                }
                if (writeRefusedReason != null) {
                    ZkWriteDisabledNote(
                        writeRefusedReason,
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    )
                }
                val canWrite = writeRefusedReason == null
                val tomorrow = today.plusDays(1)
                val nextMon = nextMondayAfter(today)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DateGridTile(
                            icon = ZkIcons.Calendar,
                            label = "Today",
                            subtitle = shortDayLabel(today, today),
                            enabled = canWrite,
                            onClick = {
                                onDismiss()
                                onPickDate(isoDay(today))
                            },
                            modifier = Modifier.weight(1f),
                        )
                        DateGridTile(
                            icon = ZkIcons.Sun,
                            label = "Tomorrow",
                            subtitle = shortDayLabel(tomorrow, today),
                            enabled = canWrite,
                            onClick = {
                                onDismiss()
                                onPickDate(isoDay(tomorrow))
                            },
                            modifier = Modifier.weight(1f),
                        )
                        DateGridTile(
                            icon = ZkIcons.CalendarDays,
                            label = "Next Monday",
                            subtitle = shortDayLabel(nextMon, today),
                            enabled = canWrite,
                            onClick = {
                                onDismiss()
                                onPickDate(isoDay(nextMon))
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DateGridTile(
                            icon = ZkIcons.CalendarSearch,
                            label = "Pick date…",
                            subtitle = null,
                            enabled = canWrite,
                            onClick = {
                                onDismiss()
                                onOpenFullPicker()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        DateGridTile(
                            icon = ZkIcons.CalendarX,
                            label = "No due date",
                            subtitle = null,
                            enabled = canWrite,
                            onClick = {
                                onDismiss()
                                onPickDate(null)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun DateGridTile(
    icon: ImageVector,
    label: String,
    subtitle: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    Column(
        modifier
            .height(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.wash)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ZkIcon(icon, tint = if (enabled) c.t1 else c.t4, size = 22.dp)
        Spacer(Modifier.height(6.dp))
        ZkText(
            text = label,
            style = Zk.type.secondary,
            color = if (enabled) c.t2 else c.t4,
            align = TextAlign.Center,
            maxLines = 1,
        )
        if (subtitle != null) {
            ZkText(
                text = subtitle,
                style = Zk.type.caption,
                color = c.t3,
                align = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}
