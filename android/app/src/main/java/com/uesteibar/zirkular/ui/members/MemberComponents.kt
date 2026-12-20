package com.uesteibar.zirkular.ui.members

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkOverlay
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Extra Lucide icons (ISC license) specific to ZIR-88 screens, drawn at ZkIcons' 2.4 stroke on a 24 box. */
internal object MemberIcons {
    val UserRoundPlus: ImageVector by lazy {
        lucideIcon(
            "user-round-plus",
            "M2 21a8 8 0 0 1 13.292-6",
            "M5,8a5,5 0 1,0 10,0a5,5 0 1,0 -10,0",
            "M19 16v6",
            "M22 19h-6",
        )
    }

    val Share2: ImageVector by lazy {
        lucideIcon(
            "share-2",
            "M15,5a3,3 0 1,0 6,0a3,3 0 1,0 -6,0",
            "M3,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0",
            "M15,19a3,3 0 1,0 6,0a3,3 0 1,0 -6,0",
            "M8.59,13.51L15.42,17.49",
            "M15.41,6.51L8.59,10.49",
        )
    }

    fun forRequestKind(name: String): ImageVector = when (name) {
        "mail" -> ZkIcons.Mail
        "file-text" -> ZkIcons.FileText
        "thumbs-up" -> ZkIcons.ThumbsUp
        "app-window" -> ZkIcons.AppWindow
        "layout-grid" -> ZkIcons.LayoutGrid
        "columns-2" -> ZkIcons.Columns2
        "list" -> ZkIcons.List
        "list-checks" -> ZkIcons.ListChecks
        "sliders-horizontal" -> ZkIcons.SlidersHorizontal
        else -> ZkIcons.MessageSquare
    }

    private fun lucideIcon(name: String, vararg paths: String): ImageVector {
        val builder = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            builder.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.4f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return builder.build()
    }
}

/**
 * Member avatar that delegates to shared [ZkAvatar] and also renders custom `avatarImage` pictures
 * on agent rounded-square tiles (matching `web/src/ui/people.tsx` and the approved ZIR-88 demo).
 */
@Composable
internal fun MemberAvatar(
    member: Member,
    size: Dp = 34.dp,
    modifier: Modifier = Modifier,
) {
    if (member.isAgent && !member.avatarImage.isNullOrBlank()) {
        val bitmap = remember(member.avatarImage) { decodeAgentImage(member.avatarImage) }
        if (bitmap != null) {
            val c = Zk.colors
            val shape = RoundedCornerShape(size * 0.28f)
            Box(
                modifier
                    .size(size)
                    .clip(shape)
                    .background(c.surface)
                    .border(1.dp, c.line, shape),
                contentAlignment = Alignment.Center,
            ) {
                Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            return
        }
    }
    ZkAvatar(
        avatar = member.avatar,
        isAgent = member.isAgent,
        modifier = modifier,
        size = size,
        image = member.avatarImage,
    )
}

private fun decodeAgentImage(uri: String): ImageBitmap? {
    val comma = uri.indexOf(',')
    if (!uri.startsWith("data:") || comma < 0 || !uri.substring(0, comma).endsWith(";base64")) return null
    return runCatching {
        val bytes = Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

/**
 * Compact pill button matching the approved ZIR-88 demo (`.pb`, `.pb.sm`, `.pb.dark`).
 */
@Composable
internal fun PillActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    dark: Boolean = false,
    small: Boolean = false,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    val c = Zk.colors
    val height = if (small) 32.dp else 38.dp
    val hPad = if (small) 12.dp else 15.dp
    val fill = if (dark) c.ink else c.wash
    val fg = if (dark) c.onInk else c.t1
    Row(
        modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = hPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (busy) {
            ZkSpinner(color = fg, size = 14.dp)
            Spacer(Modifier.width(6.dp))
        } else if (icon != null) {
            ZkIcon(icon, tint = fg, size = if (small) 14.dp else 16.dp)
            Spacer(Modifier.width(6.dp))
        }
        ZkText(
            text = label,
            style = if (small) Zk.type.secondary.copy(fontWeight = Zk.type.label.fontWeight) else Zk.type.label,
            color = fg,
        )
    }
}

/**
 * Inline confirm control matching the web and ZIR-88 demo: one button opens into `Keep | Revoke now`.
 */
@Composable
internal fun InlineRevokeConfirm(
    triggerLabel: String,
    confirming: Boolean,
    onConfirmingChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    triggerIcon: ImageVector? = null,
    small: Boolean = false,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    Box(modifier.animateContentSize(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 500f))) {
        AnimatedContent(
            targetState = confirming,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
            label = "inlineConfirm",
        ) { open ->
            if (!open) {
                PillActionButton(
                    label = triggerLabel,
                    onClick = { onConfirmingChange(true) },
                    icon = triggerIcon,
                    small = small,
                    enabled = enabled,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillActionButton(
                        label = "Keep",
                        onClick = { onConfirmingChange(false) },
                        small = small,
                        enabled = !busy,
                    )
                    PillActionButton(
                        label = "Revoke now",
                        onClick = onConfirm,
                        dark = true,
                        small = small,
                        enabled = enabled,
                        busy = busy,
                    )
                }
            }
        }
    }
}

/**
 * Bottom-anchored floating sheet matching the approved ZIR-88 demo (`04-profile-connect-phone-dark.png`,
 * `05-connect-agent-light.png`): grab bar, title + round close button, scrollable body, swipe-down & scrim dismiss.
 */
@Composable
internal fun MemberBottomSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ZkOverlay(visible, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 460f) else tween(180) },
            label = "memberSheet",
        ) { if (it) 1f else 0f }
        val scope = rememberCoroutineScope()
        val drag = remember { Animatable(0f) }
        var back by remember { mutableFloatStateOf(0f) }
        val dismissDistance = with(LocalDensity.current) { 100.dp.toPx() }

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
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .graphicsLayer {
                        alpha = p
                        translationY = (1f - p) * 40.dp.toPx() + drag.value + back * 20.dp.toPx()
                        val s = 1f - back * 0.04f
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = ZkLift.Card, color = c.sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            rememberDraggableState { delta -> scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) } },
                            Orientation.Vertical,
                            onDragStopped = { velocity ->
                                if (drag.value > dismissDistance || velocity > 1600f) onDismiss()
                                else drag.animateTo(0f, spring(stiffness = 600f))
                            },
                        ),
                ) {
                    Box(
                        Modifier
                            .padding(top = 8.dp)
                            .align(Alignment.CenterHorizontally)
                            .size(width = 36.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(c.line2),
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 22.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZkText(title, Modifier.weight(1f), style = Zk.type.headline)
                        ZkIconButton(ZkIcons.X, "Close", onDismiss, look = ZkButtonLook.Filled, size = 40.dp, iconSize = 18.dp)
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 22.dp),
                    content = content,
                )
            }
        }
    }
}

/** Monospace code / URL box with optional Copy pill (`wash` background, dimmed when [off]). */
@Composable
internal fun CodeBox(
    modifier: Modifier = Modifier,
    off: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .alpha(if (off) 0.45f else 1f)
            .clip(RoundedCornerShape(20.dp))
            .background(c.wash)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), content = content)
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/** Quiet pulsing status indicator used under pairing and connect codes. */
@Composable
internal fun WaitingStatusRow(
    text: String,
    pulsing: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val pulseAlpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "pulseDot",
        ).value
    } else {
        0f
    }
    Row(
        modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (pulsing) {
            Box(
                Modifier
                    .size(7.dp)
                    .alpha(pulseAlpha)
                    .clip(CircleShape)
                    .background(c.t3),
            )
            Spacer(Modifier.width(8.dp))
        }
        ZkText(text, style = Zk.type.secondary, color = c.t3)
    }
}

@Composable
internal fun rememberClockMillis(periodMs: Long): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) {
        while (true) {
            delay(periodMs)
            now = System.currentTimeMillis()
        }
    }
    return now
}

internal fun copyToClipboard(context: Context, label: String, text: String): Boolean = runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    true
}.getOrDefault(false)
