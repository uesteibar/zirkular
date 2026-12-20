package com.uesteibar.zirkular.ui.members

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Encodes [text] into a ZXing QR [BitMatrix] with medium error correction and quiet zone. */
fun encodeQrMatrix(text: String, quietZone: Int = 2): BitMatrix {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to quietZone,
        EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    return QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
}

/** Renders [text] as a crisp black-on-white QR [ImageBitmap] scaled cleanly to [pixels]. */
fun qrImageBitmap(text: String, pixels: Int = 512): ImageBitmap {
    val matrix = encodeQrMatrix(text)
    val w = matrix.width
    val h = matrix.height
    val scale = maxOf(1, pixels / maxOf(w, h))
    val outW = w * scale
    val outH = h * scale
    val buf = IntArray(outW * outH)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val color = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            val baseY = y * scale
            val baseX = x * scale
            for (dy in 0 until scale) {
                val rowStart = (baseY + dy) * outW + baseX
                for (dx in 0 until scale) {
                    buf[rowStart + dx] = color
                }
            }
        }
    }
    return Bitmap.createBitmap(buf, outW, outH, Bitmap.Config.ARGB_8888).asImageBitmap()
}
