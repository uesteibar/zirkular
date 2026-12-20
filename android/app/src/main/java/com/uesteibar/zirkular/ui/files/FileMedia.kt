package com.uesteibar.zirkular.ui.files

import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import com.uesteibar.zirkular.ui.icons.ZkIcon
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.MediaKind
import com.uesteibar.zirkular.replica.fileHref
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val VIDEO_RATIO = 16f / 9f
private const val PICTURE_MAX_HEIGHT = 420
private const val GONE = "File removed"
private val SCRIM = Color(0xF2000000)

/** A picture loaded with the device token. */
@Composable
fun rememberPicture(credentials: Credentials?, href: String): PictureState {
    val state = produceState<PictureState>(
        initialValue = FileLoader.cached(href)?.let { PictureState.Ready(it.asImageBitmap()) } ?: PictureState.Loading,
        credentials, href,
    ) {
        if (value is PictureState.Ready) return@produceState
        val bitmap = credentials?.let { FileLoader.picture(it, href) }
        value = if (bitmap != null) PictureState.Ready(bitmap.asImageBitmap()) else PictureState.Failed
    }
    return state.value
}

sealed interface PictureState {
    data object Loading : PictureState
    data object Failed : PictureState
    data class Ready(val image: ImageBitmap) : PictureState
}

/**
 * A picture or video of an issue's file, at the width of the text. A missing file says so, a picture
 * opens in [onOpenPicture], a video plays where it is. The caller decides what a file that is neither shows.
 */
@Composable
fun FileMedia(file: IssueFile?, alt: String, credentials: Credentials?, onOpenPicture: (IssueFile) -> Unit, modifier: Modifier = Modifier) {
    if (file == null) {
        ZkText(if (alt.isNotEmpty()) "$alt · $GONE" else GONE, modifier, style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 2)
        return
    }
    when (mediaKind(file)) {
        MediaKind.Video -> InlineVideo(file, credentials, modifier)
        MediaKind.Image -> InlinePicture(file, alt, credentials, onOpenPicture, modifier)
        null -> Unit
    }
}

@Composable
private fun InlinePicture(file: IssueFile, alt: String, credentials: Credentials?, onOpen: (IssueFile) -> Unit, modifier: Modifier) {
    val c = Zk.colors
    val label = alt.ifEmpty { file.name }
    val shape = RoundedCornerShape(14.dp)
    when (val s = rememberPicture(credentials, fileHref(file))) {
        is PictureState.Ready -> Image(
            s.image, label,
            modifier.fillMaxWidth().heightIn(max = PICTURE_MAX_HEIGHT.dp).clip(shape).clickable { onOpen(file) },
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
        )
        PictureState.Loading -> Box(modifier.fillMaxWidth().aspectRatio(VIDEO_RATIO).clip(shape).background(c.wash), Alignment.Center) { ZkSpinner() }
        PictureState.Failed -> ZkText("$label · couldn’t load", modifier, style = Zk.type.secondary, color = c.t3, maxLines = 2)
    }
}

@Composable
private fun InlineVideo(file: IssueFile, credentials: Credentials?, modifier: Modifier) {
    if (credentials == null) return
    val href = absolute(credentials, fileHref(file))
    val headers = remember(credentials) { authHeaders(credentials) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    var playing by remember { mutableStateOf(false) }
    Box(
        modifier.fillMaxWidth().aspectRatio(VIDEO_RATIO).clip(RoundedCornerShape(14.dp)).background(Color.Black)
            .semantics { contentDescription = file.name }
            .clickable {
                view?.let { v -> if (v.isPlaying) { v.pause(); playing = false } else { v.start(); playing = true } }
            },
        Alignment.Center,
    ) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    setVideoURI(Uri.parse(href), headers)
                    // Show the first frame as the poster, then wait for the person.
                    setOnPreparedListener { it.setVolume(1f, 1f); seekTo(1) }
                    setOnCompletionListener { playing = false }
                    view = this
                }
            },
            modifier = Modifier.matchParentSize(),
        )
        if (!playing) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), Alignment.Center) {
                ZkIcon(ZkIcons.Play, tint = Color.White, size = 24.dp)
            }
        }
    }
}

/** A full-screen picture with pinch zoom, drag and double-tap. */
@Composable
fun PictureViewer(file: IssueFile?, credentials: Credentials?, onClose: () -> Unit) {
    if (file == null) return
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(SCRIM)) {
            when (val s = rememberPicture(credentials, fileHref(file))) {
                is PictureState.Ready -> ZoomableImage(s.image, file.name)
                PictureState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { ZkSpinner() }
                PictureState.Failed -> Box(Modifier.fillMaxSize(), Alignment.Center) { ZkText("Couldn’t load ${file.name}", color = Color.White) }
            }
            ZkIconButton(
                ZkIcons.X, "Close", onClose,
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp),
                look = ZkButtonLook.Floating,
            )
        }
    }
}

@Composable
private fun ZoomableImage(image: ImageBitmap, description: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    Image(
        image, description,
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val next = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                        if (next > 1f || zoom != 1f) {
                            scale = next
                            offsetX += pan.x
                            offsetY += pan.y
                            event.changes.forEach { it.consume() }
                        }
                        if (scale == 1f) { offsetX = 0f; offsetY = 0f }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offsetX = 0f; offsetY = 0f } else scale = DOUBLE_TAP_ZOOM
                })
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY),
        contentScale = ContentScale.Fit,
    )
}
