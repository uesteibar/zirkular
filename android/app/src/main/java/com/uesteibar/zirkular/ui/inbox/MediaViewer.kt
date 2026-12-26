package com.uesteibar.zirkular.ui.inbox

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.PictureState
import com.uesteibar.zirkular.ui.files.rememberPicture
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlin.math.roundToInt

private val VIEWER_BG = Color(0xFF0C0C0D)
private val VIEWER_BTN = Color(0xFF1F1F22)
private val VIEWER_BTN_BORDER = Color(0x14FFFFFF)
private val VIEWER_FG = Color(0xFFF4F4F5)
private val VIEWER_MUTED = Color(0xFF8B8B94)
private val PHONE_BEZEL = Color(0xFF232326)

fun attachmentHref(id: String): String = "/api/attachments/$id"

/**
 * Full-screen dark viewer for a request's images, side-by-side/swipe compares, and sandboxed HTML demos.
 * Supports phone-frame and full-screen demo display, paging across multiple media items, and picking
 * a variant option right from the bottom dock.
 */
@Composable
fun MediaViewerDialog(
    items: List<MediaItem>,
    initialIndex: Int,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    chosenOptionId: String?,
    onPickOption: ((String) -> Unit)?,
    onClose: () -> Unit,
) {
    if (items.isEmpty()) return
    var index by remember(items, initialIndex) { mutableIntStateOf(initialIndex.coerceIn(0, items.lastIndex)) }
    val item = items[index]
    var compareSwipe by remember(item.key) {
        mutableStateOf(item is MediaItem.Compare && item.initialSwipe)
    }
    var demoFullScreen by remember(item.key) {
        mutableStateOf(item is MediaItem.Demo && item.frame == DemoFrame.Desktop)
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(VIEWER_BG)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar
            OwnLineWhenTight(
                own = 1,
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                ViewerRoundButton(ZkIcons.X, "Close", onClose)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.optionId != null && item.optionId == chosenOptionId) {
                        ZkIcon(ZkIcons.Check, tint = VIEWER_FG, size = 16.dp)
                    }
                    ZkText(
                        item.label,
                        Modifier.weight(1f, fill = false),
                        style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                        color = VIEWER_FG,
                        maxLines = Int.MAX_VALUE,
                    )
                    if (items.size > 1) {
                        ZkText("${index + 1}/${items.size}", style = Zk.type.caption, color = VIEWER_MUTED)
                    }
                }
                when (item) {
                    is MediaItem.Compare -> {
                        ViewerModePill(
                            label = if (compareSwipe) "Side" else "Swipe",
                            icon = if (compareSwipe) ZkIcons.Columns2 else ZkIcons.MoveHorizontal,
                            onClick = { compareSwipe = !compareSwipe },
                        )
                    }
                    is MediaItem.Demo -> {
                        ViewerModePill(
                            label = if (demoFullScreen) "Phone" else "Full",
                            icon = if (demoFullScreen) ZkIcons.Smartphone else ZkIcons.Maximize2,
                            onClick = { demoFullScreen = !demoFullScreen },
                        )
                        SandboxBadge(onDark = true)
                    }
                    is MediaItem.Image -> Unit
                }
            }

            // Stage
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = if (item is MediaItem.Demo && demoFullScreen) 0.dp else 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                // One stage per item, as the web remounts it: zoom, pan and a compare's split start fresh on each.
                key(item.key) {
                    when (item) {
                        is MediaItem.Image -> ViewerImageStage(item.attachment, item.label, credentials)
                        is MediaItem.Compare -> ViewerCompareStage(item.a, item.b, compareSwipe, credentials)
                        is MediaItem.Demo -> ViewerDemoStage(
                            attachment = item.attachment,
                            fullScreen = demoFullScreen,
                            credentials = credentials,
                            api = api,
                            ticketCache = ticketCache,
                        )
                    }
                }
                if (items.size > 1) {
                    if (index > 0) {
                        ViewerRoundButton(
                            ZkIcons.ChevronLeft, "Previous", { index-- },
                            Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
                        )
                    }
                    if (index < items.lastIndex) {
                        ViewerRoundButton(
                            ZkIcons.ChevronRight, "Next", { index++ },
                            Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
                        )
                    }
                }
            }

            // Bottom dock or hint
            val optId = item.optionId
            if (optId != null && onPickOption != null) {
                val isChosen = optId == chosenOptionId
                OwnLineWhenTight(
                    own = 0,
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                        // A pill at one line; taller, the corners stay clear of the text.
                        .clip(RoundedCornerShape(28.dp))
                        .background(VIEWER_BTN)
                        .padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    ZkText(
                        item.label,
                        style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                        color = VIEWER_FG,
                        maxLines = Int.MAX_VALUE,
                    )
                    Box(
                        Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(if (isChosen) Color(0xFF2C2C30) else VIEWER_FG)
                            .clickable(role = Role.Button) {
                                onPickOption(optId)
                                onClose()
                            }
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ZkText(
                            if (isChosen) "Selected" else "Pick ${item.label}",
                            style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isChosen) VIEWER_FG else VIEWER_BG,
                            maxLines = Int.MAX_VALUE,
                            align = TextAlign.Center,
                        )
                    }
                }
            } else {
                val foot = when (item) {
                    is MediaItem.Demo -> "Isolated WebView · no network beyond ticket · no cookies"
                    is MediaItem.Compare -> if (compareSwipe) "Drag the handle to compare A and B" else "Tap Swipe for an interactive slider"
                    is MediaItem.Image -> "Pinch or double-tap to zoom"
                }
                ZkText(
                    foot,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    style = Zk.type.caption,
                    color = VIEWER_MUTED,
                    maxLines = 3,
                    align = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * The children in one line, the one at [own] filling what the others leave. When its text would not fit
 * there on one line, it takes a line of its own at the full width: above the others if it is the first
 * child, under them if not. The others then keep the first at the start and the rest at the end.
 */
@Composable
private fun OwnLineWhenTight(own: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 10.dp.roundToPx()
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val others = measurables.filterIndexed { i, _ -> i != own }.map { it.measure(loose) }
        val room = (width - others.sumOf { it.width + gap }).coerceAtLeast(0)
        val fits = measurables[own].maxIntrinsicWidth(constraints.maxHeight) <= room
        val wide = if (fits) room else width
        val mine = measurables[own].measure(loose.copy(minWidth = wide, maxWidth = wide))
        val line = others.maxOfOrNull { it.height } ?: 0
        val height = if (fits) maxOf(line, mine.height) else mine.height + gap + line
        layout(width, height) {
            if (fits) {
                var x = 0
                val all = others.toMutableList<Placeable>().apply { add(own, mine) }
                all.forEach {
                    it.placeRelative(x, Alignment.CenterVertically.align(it.height, height))
                    x += it.width + gap
                }
            } else {
                val mineFirst = own == 0
                val top = if (mineFirst) mine.height + gap else 0
                var end = width
                others.drop(if (mineFirst) 0 else 1).asReversed().forEach {
                    end -= it.width
                    it.placeRelative(end, top + (line - it.height) / 2)
                    end -= gap
                }
                if (!mineFirst) others.firstOrNull()?.let { it.placeRelative(0, (line - it.height) / 2) }
                mine.placeRelative(0, if (mineFirst) 0 else line + gap)
            }
        }
    }
}

@Composable
private fun ViewerRoundButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(VIEWER_BTN)
            .border(1.dp, VIEWER_BTN_BORDER, CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(icon, tint = VIEWER_FG, size = 20.dp)
    }
}

@Composable
private fun ViewerModePill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(VIEWER_BTN)
            .border(1.dp, VIEWER_BTN_BORDER, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ZkIcon(icon, tint = VIEWER_FG, size = 15.dp)
        ZkText(label, style = Zk.type.caption.copy(fontWeight = FontWeight.Medium), color = VIEWER_FG)
    }
}

@Composable
private fun ViewerImageStage(attachment: String, label: String, credentials: Credentials?) {
    when (val pic = rememberPicture(credentials, attachmentHref(attachment))) {
        is PictureState.Ready -> ZoomableViewerImage(pic.image, label)
        PictureState.Loading -> ZkSpinner(color = VIEWER_FG)
        PictureState.Failed -> ZkText("Couldn’t load $label", color = VIEWER_MUTED)
    }
}

@Composable
private fun ZoomableViewerImage(image: Painter, description: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    Image(
        image,
        description,
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val next = (scale * zoom).coerceIn(1f, 6f)
                        if (next > 1f || zoom != 1f) {
                            scale = next
                            offsetX += pan.x
                            offsetY += pan.y
                            event.changes.forEach { it.consume() }
                        }
                        if (scale == 1f) {
                            offsetX = 0f
                            offsetY = 0f
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    } else {
                        scale = 2.5f
                    }
                })
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY),
        contentScale = ContentScale.Fit,
    )
}

@Composable
private fun ViewerCompareStage(a: Pane, b: Pane, swipe: Boolean, credentials: Credentials?) {
    val picA = rememberPicture(credentials, attachmentHref(a.attachment))
    val picB = rememberPicture(credentials, attachmentHref(b.attachment))
    if (!swipe) {
        val sides = listOf(Triple("A", a, picA), Triple("B", b, picB))
        val gap = Arrangement.spacedBy(10.dp)
        // The labels and the pictures are rows of their own: a label that wraps does not move one picture down.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                sides.forEach { (badge, pane, _) ->
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CompareBadge(badge, onDark = true)
                        ZkText(pane.label, style = Zk.type.secondary, color = VIEWER_FG, maxLines = Int.MAX_VALUE)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
                sides.forEach { (_, pane, pic) ->
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(VIEWER_BTN),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (pic) {
                            is PictureState.Ready -> Image(pic.image, pane.label, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                            PictureState.Loading -> Box(Modifier.height(220.dp), Alignment.Center) { ZkSpinner(color = VIEWER_FG) }
                            PictureState.Failed -> Box(Modifier.height(220.dp), Alignment.Center) { ZkText("Failed", color = VIEWER_MUTED) }
                        }
                    }
                }
            }
        }
        return
    }

    if (picA !is PictureState.Ready || picB !is PictureState.Ready) {
        if (picA is PictureState.Failed || picB is PictureState.Failed) {
            ZkText("Couldn’t load comparison images", color = VIEWER_MUTED)
        } else {
            ZkSpinner(color = VIEWER_FG)
        }
        return
    }

    var split by remember { mutableFloatStateOf(0.5f) }
    val ratio = (picA.image.intrinsicSize.width / picA.image.intrinsicSize.height.coerceAtLeast(1f)).coerceIn(0.4f, 2.2f)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(14.dp))
            .background(VIEWER_BTN)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    split = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    split = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                }
            },
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        // Base image B
        Image(picB.image, b.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        // Top clipped image A
        Image(
            picA.image,
            a.label,
            Modifier.fillMaxSize().clip(LeftFractionShape(split)),
            contentScale = ContentScale.Crop,
        )
        // Divider line + knob
        val xPx = (widthPx * split).roundToInt()
        Box(
            Modifier
                .offset { IntOffset(xPx - 1, 0) }
                .width(2.dp)
                .fillMaxHeight()
                .background(Color.White),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset(xPx - 20.dp.roundToPx(), 0) }
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            ZkIcon(ZkIcons.MoveHorizontal, tint = Color(0xFF18181B), size = 18.dp)
        }
        // Labels A / B, half the width each so that long ones wrap instead of meeting.
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f), Alignment.TopStart) { CompareOverlayTag("A", a.label) }
            Box(Modifier.weight(1f), Alignment.TopEnd) { CompareOverlayTag("B", b.label) }
        }
    }
}

private class LeftFractionShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, 0f, size.width * fraction.coerceIn(0f, 1f), size.height))
}

@Composable
private fun CompareOverlayTag(letter: String, label: String) {
    Row(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC0C0C0D))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        CompareBadge(letter, onDark = true)
        ZkText(label, Modifier.weight(1f, fill = false), style = Zk.type.caption, color = Color.White, maxLines = 8)
    }
}

@Composable
fun CompareBadge(letter: String, onDark: Boolean = false) {
    val c = Zk.colors
    val isB = letter == "B"
    val bg = when {
        onDark && !isB -> Color.White
        onDark && isB -> Color.Transparent
        !isB -> c.ink
        else -> c.bg
    }
    val fg = when {
        onDark && !isB -> Color(0xFF18181B)
        onDark && isB -> Color.White
        !isB -> c.onInk
        else -> c.t1
    }
    val border = if (onDark) Color.White else c.ink
    // The square grows with the letter's size, which follows the reader's font size.
    val side = with(LocalDensity.current) { 18.sp.toDp() }.coerceAtLeast(18.dp)
    Box(
        Modifier
            .size(side)
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .then(if (isB) Modifier.border(1.5.dp, border, RoundedCornerShape(5.dp)) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        ZkText(letter, style = Zk.type.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold), color = fg)
    }
}

@Composable
private fun ViewerDemoStage(
    attachment: String,
    fullScreen: Boolean,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
) {
    var ticketUrl by remember(attachment) { mutableStateOf<String?>(null) }
    var error by remember(attachment) { mutableStateOf<String?>(null) }

    LaunchedEffect(attachment, credentials) {
        if (credentials == null) {
            error = "Not signed in"
            return@LaunchedEffect
        }
        error = null
        ticketUrl = null
        runCatching { ticketCache.urlFor(api, credentials, attachment) }
            .onSuccess { ticketUrl = it }
            .onFailure { error = it.message ?: "Could not open demo" }
    }

    when {
        error != null -> ZkText(error.orEmpty(), color = VIEWER_MUTED)
        ticketUrl == null -> ZkSpinner(color = VIEWER_FG)
        fullScreen -> {
            SandboxedDemoWebView(
                ticketUrl = ticketUrl!!,
                modifier = Modifier.fillMaxSize().clipToBounds(),
                interactive = true,
            )
        }
        else -> {
            // Phone frame matching inbox-demo.html (.mini)
            Box(
                Modifier
                    .widthIn(max = 310.dp)
                    .fillMaxWidth(0.82f)
                    .aspectRatio(9f / 18f)
                    .clip(RoundedCornerShape(30.dp))
                    .background(Color.White)
                    .border(6.dp, PHONE_BEZEL, RoundedCornerShape(30.dp))
                    .padding(6.dp)
                    .clip(RoundedCornerShape(24.dp)),
            ) {
                SandboxedDemoWebView(
                    ticketUrl = ticketUrl!!,
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                )
            }
        }
    }
}
