package com.uesteibar.zirkular.ui.inbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.PictureState
import com.uesteibar.zirkular.ui.files.rememberPicture
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.delay
import java.net.URLEncoder
import kotlin.math.roundToLong

private const val MINUTE_MS = 60_000L

/** Compact relative timestamp matching the approved demo (`now`, `14m`, `2h`, `3d`). */
fun relTime(at: Long, now: Long): String {
    val m = ((now - at).coerceAtLeast(0L) / MINUTE_MS)
    if (m < 1) return "now"
    if (m < 60) return "${m}m"
    val h = (m.toDouble() / 60.0).roundToLong()
    if (h < 24) return "${h}h"
    val d = (h.toDouble() / 24.0).roundToLong()
    return "${d}d"
}

/** Longer relative timestamp for detail pages (`just now`, `14 min ago`, `2 hours ago`, `yesterday`, `3 days ago`). */
fun relTimeLong(at: Long, now: Long): String {
    val m = ((now - at).coerceAtLeast(0L) / MINUTE_MS)
    if (m < 1) return "just now"
    if (m < 60) return "$m min ago"
    val h = (m.toDouble() / 60.0).roundToLong()
    if (h < 24) return "$h ${if (h == 1L) "hour" else "hours"} ago"
    return if (h < 48) "yesterday" else "${(h.toDouble() / 24.0).roundToLong()} days ago"
}

/** Small square app tile (fetched icon or first-letter fallback in ink), with optional name. */
@Composable
fun AppBadge(
    app: AppInfo,
    credentials: Credentials?,
    modifier: Modifier = Modifier,
    showName: Boolean = true,
    iconSize: Dp = 16.dp,
) {
    val c = Zk.colors
    val label = remember(app) { appName(app) }
    val href = remember(app.domain) {
        "/api/apps/${URLEncoder.encode(app.domain.trim().lowercase(), "UTF-8")}/icon"
    }
    val pic = if (credentials != null) rememberPicture(credentials, href) else PictureState.Failed
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            Modifier
                .size(iconSize)
                .clip(RoundedCornerShape(4.dp))
                .background(if (pic is PictureState.Ready) c.surface else c.t1),
            contentAlignment = Alignment.Center,
        ) {
            if (pic is PictureState.Ready) {
                val mono = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
                Image(pic.image, label, Modifier.size(iconSize), contentScale = ContentScale.Crop, colorFilter = mono)
            } else {
                ZkText(
                    text = label.take(1).uppercase(),
                    style = Zk.type.caption.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold),
                    color = c.bg,
                )
            }
        }
        if (showName) {
            ZkText(label, style = Zk.type.secondary, color = c.t2)
        }
    }
}

/** Hollow circle for pending, filled ink circle for answered. */
@Composable
fun Pips(requests: List<AgentRequest>, modifier: Modifier = Modifier) {
    val c = Zk.colors
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        requests.forEach { r ->
            val answered = r.state == AgentRequest.ANSWERED
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .then(
                        if (answered) {
                            Modifier.background(c.ink)
                        } else {
                            Modifier.border(1.5.dp, c.t3, CircleShape)
                        },
                    ),
            )
        }
    }
}

/** Small monochrome ink pill marking a recommended option. */
@Composable
fun RecommendedBadge(modifier: Modifier = Modifier) {
    val c = Zk.colors
    Box(
        modifier
            .heightIn(min = 20.dp)
            .clip(CircleShape)
            .background(c.ink)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        // One word, so a narrow column makes it smaller: it cannot wrap, and half a word says nothing.
        val style = Zk.type.caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onInk)
        BasicText(
            "Recommended",
            style = style,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
        )
    }
}

/** Quiet outlined tag indicating a sandboxed HTML demo. */
@Composable
fun SandboxBadge(modifier: Modifier = Modifier, onDark: Boolean = false) {
    val c = Zk.colors
    val fg = if (onDark) androidx.compose.ui.graphics.Color(0xFFA1A1AA) else c.t3
    val border = if (onDark) androidx.compose.ui.graphics.Color(0xFF3A3A3F) else c.line2
    Box(
        modifier
            .heightIn(min = 20.dp)
            .clip(RoundedCornerShape(6.dp))
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZkText("Sandboxed", style = Zk.type.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium), color = fg)
    }
}

/** Issue chip inside a request or bundle property band, opening `issue/{key}`. */
@Composable
fun RequestIssueChip(
    issueKey: String,
    issue: Issue?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    Row(
        modifier
            .heightIn(min = 30.dp)
            .clip(CircleShape)
            .background(c.bg)
            .border(1.dp, c.line, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val status = IssueStatus.entries.firstOrNull { it.wire == issue?.status } ?: IssueStatus.Todo
        StatusGlyph(status, size = 14.dp)
        ZkText(issueKey, style = Zk.type.mono.copy(fontSize = 12.sp), color = c.t3)
        if (issue != null) {
            ZkText(issue.title, Modifier.weight(1f, fill = false), style = Zk.type.secondary, color = c.t2)
        }
        ZkIcon(ZkIcons.ChevronRight, tint = c.t3, size = 14.dp)
    }
}

/** Quiet outlined info chip inside the property band (kind, app). */
@Composable
fun RequestInfoChip(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val c = Zk.colors
    Row(
        modifier
            .heightIn(min = 30.dp)
            .clip(CircleShape)
            .background(c.bg)
            .border(1.dp, c.line, CircleShape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
    }
}

/**
 * Floating two-line receipt above the bottom pill after answering or archiving (`06-receipt-after-send-dark.png`).
 * Disappears after [InboxReceiptData.durationMs] unless Undo is tapped first.
 */
@Composable
fun InboxReceiptHost(
    receipt: InboxReceiptData?,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = ZkDimens.pill + ZkDimens.pillLift + 16.dp,
) {
    var shown by remember { mutableStateOf(receipt) }
    if (receipt != null) shown = receipt

    LaunchedEffect(receipt?.id) {
        val current = receipt ?: return@LaunchedEffect
        delay(current.durationMs)
        onDismiss(current.id)
    }

    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 12.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = receipt != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            shown?.let { data ->
                ReceiptCard(
                    data = data,
                    onUndo = {
                        onDismiss(data.id)
                        data.onUndo?.invoke()
                    },
                )
            }
        }
    }
}

/** Whether a receipt still offers Undo at [now]: always, unless its window ([InboxReceiptData.undoUntil]) closed. */
internal fun offersUndo(data: InboxReceiptData, now: Long): Boolean =
    data.onUndo != null && (data.undoUntil == null || now < data.undoUntil)

@Composable
private fun ReceiptCard(data: InboxReceiptData, onUndo: () -> Unit) {
    val c = Zk.colors
    // Undo goes away when its window closes, even while the receipt is still up.
    var undoable by remember(data.id) { mutableStateOf(offersUndo(data, System.currentTimeMillis())) }
    LaunchedEffect(data.id) {
        val until = data.undoUntil ?: return@LaunchedEffect
        val left = until - System.currentTimeMillis()
        if (left > 0) delay(left)
        undoable = false
    }
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .zkFloating(shape, lift = 0.8f)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(c.ink),
            contentAlignment = Alignment.Center,
        ) {
            ZkIcon(ZkIcons.Check, tint = c.onInk, size = 16.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            ZkText(
                data.title,
                style = Zk.type.label.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = c.t1,
            )
            if (!data.subtitle.isNullOrEmpty()) {
                ZkText(
                    data.subtitle,
                    style = Zk.type.caption,
                    color = c.t3,
                )
            }
        }
        if (data.onUndo != null) {
            // Past the window the button keeps its room, so the row does not jump under a thumb that was
            // aiming at Undo: the space stays, the offer goes.
            Box(
                Modifier
                    .heightIn(min = 40.dp)
                    .alpha(if (undoable) 1f else 0f)
                    .then(if (undoable) Modifier else Modifier.clearAndSetSemantics {})
                    .clip(CircleShape)
                    .background(c.hover)
                    .clickable(enabled = undoable, role = Role.Button, onClick = onUndo)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                ZkText(
                    "Undo",
                    style = Zk.type.label.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = c.t1,
                )
            }
        }
    }
}

/** Human-readable comma/and list of distinct asker short names. */
fun askerNames(ids: List<String>, shortName: (String) -> String): String {
    val names = ids.map(shortName)
    return when {
        names.isEmpty() -> "An agent"
        names.size <= 2 -> names.joinToString(" and ")
        else -> "${names[0]} and ${names.size - 1} more"
    }
}
