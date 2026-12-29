package com.uesteibar.zirkular.releases

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val BUFFER_BYTES = 64 * 1024

/** What was downloaded is not the file that was published. */
class WrongFileException : IOException("not the published file")

/** Puts the APK of a release in [folder], which holds nothing else. */
class ApkDownload(private val http: OkHttpClient, private val folder: File) {
    /**
     * The published APK: the one that is there already, or a new download. [onShare] hears how much of it has come,
     * from 0 to 1. Any other bytes than the published ones are removed, with a [WrongFileException].
     */
    suspend fun fetch(file: UpdateFile, userAgent: String, onShare: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val apk = File(folder, "zirkular-${file.version}.apk")
        if (apk.length() == file.size && sha256Of(apk) == file.sha256) return@withContext apk
        clear()
        folder.mkdirs()
        val part = File(folder, "${apk.name}.part")
        try {
            // Without gzip the answer says how long it is.
            val request = Request.Builder().url(file.url).header("User-Agent", userAgent).header("Accept-Encoding", "identity").build()
            http.answering(request) { save(it, file, part, onShare) }
            if (!part.renameTo(apk)) throw IOException("could not keep the download")
        } finally {
            part.delete()
        }
        apk
    }

    fun clear() {
        folder.deleteRecursively()
    }

    private fun save(response: Response, file: UpdateFile, part: File, onShare: (Float) -> Unit) {
        if (!response.isSuccessful) throw IOException("the answer is ${response.code}")
        val body = response.body
        if (body.contentLength() !in setOf(-1L, file.size)) throw WrongFileException()
        val digest = MessageDigest.getInstance(SHA_256)
        var saved = 0L
        part.outputStream().use { out ->
            body.byteStream().forEachChunk { bytes, count ->
                saved += count
                if (saved > file.size) throw WrongFileException()
                digest.update(bytes, 0, count)
                out.write(bytes, 0, count)
                onShare(saved.toFloat() / file.size)
            }
        }
        if (saved != file.size || digest.hex() != file.sha256) throw WrongFileException()
    }
}

private const val SHA_256 = "SHA-256"

private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

private fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance(SHA_256)
    file.inputStream().use { it.forEachChunk { bytes, count -> digest.update(bytes, 0, count) } }
    return digest.hex()
}

private inline fun InputStream.forEachChunk(use: (bytes: ByteArray, count: Int) -> Unit) {
    val buffer = ByteArray(BUFFER_BYTES)
    while (true) {
        val count = read(buffer)
        if (count < 0) return
        use(buffer, count)
    }
}

/** Asks on this thread. Cancelling the coroutine ends a read that waits. */
private suspend fun <T> OkHttpClient.answering(request: Request, use: (Response) -> T): T = coroutineScope {
    val call = newCall(request)
    val stopper = launch {
        try {
            awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        call.execute().use(use)
    } finally {
        stopper.cancel()
    }
}
