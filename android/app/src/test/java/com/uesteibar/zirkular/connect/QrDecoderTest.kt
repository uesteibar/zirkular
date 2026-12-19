package com.uesteibar.zirkular.connect

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
    private val link = "zirkular://pair?server=http%3A%2F%2Fzk.example.test%3A4000&code=K7Q2-9XPM"

    /** A camera's luminance plane: one byte per pixel, rows padded to [rowStride]. */
    private fun frame(text: String?, size: Int, rowStride: Int): ByteArray {
        val bytes = ByteArray(rowStride * size) { 0xFF.toByte() }
        if (text == null) return bytes
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        for (y in 0 until size) for (x in 0 until size) {
            if (matrix[x, y]) bytes[y * rowStride + x] = 0x10
        }
        return bytes
    }

    @Test
    fun `reads a QR from a frame whose rows are padded`() {
        val decoder = QrDecoder()

        assertEquals(link, decoder.decode(frame(link, 320, rowStride = 384), 320, 320, rowStride = 384))
        assertEquals(link, decoder.decode(frame(link, 320, rowStride = 320), 320, 320, rowStride = 320))
    }

    @Test
    fun `a frame without a QR reads as nothing`() {
        assertNull(QrDecoder().decode(frame(null, 320, rowStride = 384), 320, 320, rowStride = 384))
    }
}
