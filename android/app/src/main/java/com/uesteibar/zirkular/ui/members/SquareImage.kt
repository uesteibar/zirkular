package com.uesteibar.zirkular.ui.members

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Turns a chosen photo into the small square picture the server takes (`web/src/views/squareImage.ts`):
 * a `data:image/webp;base64,...` or `data:image/png;base64,...` URI of at most 32 KB.
 */

const val MAX_IMAGE_BYTES = 32 * 1024
const val AVATAR_SIDE = 128
const val NOT_A_PICTURE = "That file is not a picture. Choose a PNG, JPEG or WebP image."
const val TOO_BIG = "That picture cannot be made small enough. Try a simpler one."

private const val WEBP = "image/webp"
private const val PNG = "image/png"
private val WEBP_QUALITIES = intArrayOf(90, 80, 70, 60, 50, 40, 30, 20)
private val PNG_SIDE_FACTORS = doubleArrayOf(1.0, 0.875, 0.75, 0.625, 0.5)

/** Thrown for a file the user can fix by picking another picture. */
class PictureException(message: String) : Exception(message)

/** Decoded byte length of a base64 `data:` URI. */
fun decodedDataUriBytes(uri: String): Int {
    val comma = uri.indexOf(',')
    if (comma < 0) return 0
    val b64 = uri.substring(comma + 1)
    val padding = when {
        b64.endsWith("==") -> 2
        b64.endsWith("=") -> 1
        else -> 0
    }
    return (b64.length / 4) * 3 - padding
}

private fun mediaTypeOf(uri: String): String {
    val semi = uri.indexOf(';')
    return if (uri.startsWith("data:") && semi > 5) uri.substring(5, semi) else ""
}

/**
 * Pure encoding strategy matching `web/src/views/squareImage.ts`:
 * tries WebP at falling quality, then PNG at falling dimensions, returning null if nothing fits.
 */
fun encodeUnderLimit(
    side: Int,
    encode: (mimeType: String, quality: Int, targetSide: Int) -> String?,
): String? {
    for (quality in WEBP_QUALITIES) {
        val uri = encode(WEBP, quality, side) ?: break
        if (mediaTypeOf(uri) != WEBP) break
        if (decodedDataUriBytes(uri) <= MAX_IMAGE_BYTES) return uri
    }
    for (factor in PNG_SIDE_FACTORS) {
        val scaled = maxOf(1, (side * factor).roundToInt())
        val uri = encode(PNG, 100, scaled) ?: continue
        if (decodedDataUriBytes(uri) <= MAX_IMAGE_BYTES) return uri
    }
    return null
}

/** Crops to centred square and encodes as a `data:` URI under [MAX_IMAGE_BYTES]. */
fun squareImageFromBitmap(source: Bitmap): String {
    val short = min(source.width, source.height)
    if (short < 1) throw PictureException(NOT_A_PICTURE)
    val x = (source.width - short) / 2
    val y = (source.height - short) / 2
    val cropped = Bitmap.createBitmap(source, x, y, short, short)
    val baseSide = min(AVATAR_SIDE, short)
    val cache = mutableMapOf<Int, Bitmap>()
    try {
        val uri = encodeUnderLimit(baseSide) { mime, quality, targetSide ->
            val bmp = cache.getOrPut(targetSide) {
                if (targetSide == cropped.width) {
                    cropped
                } else {
                    Bitmap.createScaledBitmap(cropped, targetSide, targetSide, true)
                }
            }
            val out = ByteArrayOutputStream()
            val format = if (mime == WEBP) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.PNG
            if (!bmp.compress(format, quality, out)) return@encodeUnderLimit null
            val bytes = out.toByteArray()
            "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
        }
        return uri ?: throw PictureException(TOO_BIG)
    } finally {
        cache.values.forEach { if (it !== cropped && !it.isRecycled) it.recycle() }
        if (cropped !== source && !cropped.isRecycled) cropped.recycle()
    }
}

/** Decodes a picked image URI (respecting EXIF orientation via [ImageDecoder]) into a square `data:` URI. */
fun squareImageFromUri(resolver: ContentResolver, uri: Uri): String {
    val mime = resolver.getType(uri)
    if (mime != null && (!mime.startsWith("image/") || mime == "image/svg+xml")) {
        throw PictureException(NOT_A_PICTURE)
    }
    val bitmap = try {
        val source = ImageDecoder.createSource(resolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val short = min(info.size.width, info.size.height)
            if (short > AVATAR_SIDE * 4) {
                decoder.setTargetSampleSize(short / (AVATAR_SIDE * 2))
            }
        }
    } catch (_: Throwable) {
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw PictureException(NOT_A_PICTURE)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw PictureException(NOT_A_PICTURE)
    }
    return try {
        squareImageFromBitmap(bitmap)
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}
