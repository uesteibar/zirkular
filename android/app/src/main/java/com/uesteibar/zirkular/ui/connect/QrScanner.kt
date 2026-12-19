package com.uesteibar.zirkular.ui.connect

import android.util.Size
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.uesteibar.zirkular.connect.QrDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import java.util.concurrent.Executors

/**
 * The back camera's preview with a QR reader on its frames (CameraX + ZXing). [onText] runs on
 * the main thread for every frame that holds a QR code; [onUnavailable] when there is no camera
 * to use.
 */
@Composable
fun QrScanner(onText: (String) -> Unit, onUnavailable: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    val deliver by rememberUpdatedState(onText)
    val fail by rememberUpdatedState(onUnavailable)

    LaunchedEffect(owner) {
        val preview = Preview.Builder().build().apply { setSurfaceProvider { request = it } }
        val frames = Executors.newSingleThreadExecutor()
        val reader = FrameReader { text -> context.mainExecutor.execute { deliver(text) } }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .build()
            .apply { setAnalyzer(frames, reader) }
        val provider = try {
            ProcessCameraProvider.awaitInstance(context).also {
                it.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        } catch (e: CancellationException) {
            frames.shutdown()
            throw e
        } catch (_: Exception) {
            frames.shutdown()
            fail()
            return@LaunchedEffect
        }
        try {
            awaitCancellation()
        } finally {
            provider.unbind(preview, analysis)
            frames.shutdown()
        }
    }

    Box(modifier) {
        request?.let { CameraXViewfinder(surfaceRequest = it, modifier = Modifier.fillMaxSize()) }
        ScanBrackets(Modifier.fillMaxSize())
    }
}

/** Reads each frame's luminance plane; the buffer is kept between frames. */
private class FrameReader(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val decoder = QrDecoder()
    private var luma = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        image.use {
            val plane = it.planes[0]
            val size = plane.rowStride * it.height
            if (luma.size != size) luma = ByteArray(size)
            val buffer = plane.buffer
            buffer.rewind()
            buffer.get(luma, 0, minOf(buffer.remaining(), size))
            decoder.decode(luma, it.width, it.height, plane.rowStride)?.let(onText)
        }
    }
}

/** Four white corners that frame where the code goes. */
@Composable
fun ScanBrackets(modifier: Modifier = Modifier, color: Color = Color.White) {
    Canvas(modifier) {
        val inset = 40.dp.toPx()
        val arm = 28.dp.toPx()
        val stroke = 3.dp.toPx()
        val l = inset
        val t = inset
        val r = size.width - inset
        val b = size.height - inset
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(color, Offset(x, y), Offset(x + dx * arm, y), stroke, StrokeCap.Round)
            drawLine(color, Offset(x, y), Offset(x, y + dy * arm), stroke, StrokeCap.Round)
        }
        corner(l, t, 1f, 1f)
        corner(r, t, -1f, 1f)
        corner(l, b, 1f, -1f)
        corner(r, b, -1f, -1f)
    }
}

private val ANALYSIS_SIZE = Size(1280, 720)
