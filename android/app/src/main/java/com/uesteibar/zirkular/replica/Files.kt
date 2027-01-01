package com.uesteibar.zirkular.replica

import java.net.URLEncoder

/** Where the server serves the bytes of a file. The name after the id is only for people: the id decides. */
const val FILE_ROUTE = "/api/files"

private val FILE_URL = Regex("""^/api/files/(a_[0-9a-f]+)/[^/?#\s]+$""")
private val REFERENCE = Regex("""\]\((/api/files/a_[0-9a-f]+/[^/?#\s)]+)\)""")

// HEIC is here for a file still on the phone: the server makes a JPEG of it, and never answers with a HEIC type.
private val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/avif", "image/heic", "image/heif")
private val VIDEO_TYPES = setOf("video/mp4", "video/webm", "video/quicktime")
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "heic", "heif", "hif")
private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov")

private val SIZE_UNITS = listOf("B", "KB", "MB", "GB")
private const val KILO = 1024.0
private const val ROUND_ABOVE = 10

/** JavaScript's `encodeURIComponent`, which the web builds file addresses with. */
private fun encodeComponent(text: String): String =
    URLEncoder.encode(text, "UTF-8")
        .replace("+", "%20")
        .replace("%21", "!").replace("%7E", "~").replace("%27", "'").replace("%28", "(").replace("%29", ")")

/** The address the server gives a file, ending in its own name so a saved copy keeps it. */
fun fileHref(file: IssueFile): String =
    "$FILE_ROUTE/${encodeComponent(file.id)}/${encodeComponent(file.name).replace("(", "%28").replace(")", "%29")}"

/** The file a Markdown address names, only when it is the server's own relative address for one. */
fun fileIdOfUrl(url: String): String? = FILE_URL.find(url)?.groupValues?.get(1)

enum class MediaKind { Image, Video }

/**
 * A picture or a video, by the type the server decided from the bytes. A file still on this device
 * has no such type: the extension says what to expect.
 */
fun mediaKind(file: IssueFile): MediaKind? = mediaKind(file.type, file.name)

fun mediaKind(type: String, name: String): MediaKind? {
    if (type in IMAGE_TYPES) return MediaKind.Image
    if (type in VIDEO_TYPES) return MediaKind.Video
    if (type.isNotEmpty()) return null
    val extension = name.substringAfterLast('.', "").lowercase()
    return when (extension) {
        in IMAGE_EXTENSIONS -> MediaKind.Image
        in VIDEO_EXTENSIONS -> MediaKind.Video
        else -> null
    }
}

fun formatSize(bytes: Long): String {
    var value = bytes.toDouble()
    var unit = 0
    while (value >= KILO && unit < SIZE_UNITS.lastIndex) {
        value /= KILO
        unit++
    }
    val text = if (value >= ROUND_ABOVE || unit == 0) Math.round(value).toString() else tenths(value)
    return "$text ${SIZE_UNITS[unit]}"
}

private fun tenths(value: Double): String {
    val rounded = Math.round(value * 10)
    return if (rounded % 10 == 0L) (rounded / 10).toString() else "${rounded / 10}.${rounded % 10}"
}

/** What goes in a description or comment to show or offer the file: a picture or video in place, anything else as a link. */
fun fileMarkdown(file: IssueFile): String {
    val label = file.name.replace(Regex("""[\[\]\n\r]"""), " ")
    return "${if (mediaKind(file) != null) "!" else ""}[$label](${fileHref(file)})"
}

/** The files an issue shows in its list: its own, but not those held in a comment still being written. Oldest first. */
fun visibleFiles(files: Map<String, IssueFile>, issueKey: String, held: Set<String>): List<IssueFile> =
    files.values
        .filter { it.issueKey == issueKey && (it.commentId != null || it.id !in held) }
        .sortedWith(compareBy<IssueFile> { it.at }.thenBy { it.id })

/** The files a text points at, as a picture or a link: what a comment already shows by itself. */
fun referencedFileIds(text: String): Set<String> =
    REFERENCE.findAll(text).mapNotNull { fileIdOfUrl(it.groupValues[1]) }.toSet()

private val EMBED = Regex("""!?\[[^\[\]]*]\((/api/files/a_[0-9a-f]+/[^/?#\s)]+)\)""")

/** [text] without its pictures and links of [ids]. */
fun withoutFiles(text: String, ids: Set<String>): String =
    EMBED.replace(text) { if (fileIdOfUrl(it.groupValues[1]) in ids) "" else it.value }.trim()
