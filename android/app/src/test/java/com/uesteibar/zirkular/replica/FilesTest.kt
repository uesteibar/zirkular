package com.uesteibar.zirkular.replica

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class FilesTest {
    private fun file(id: String = "a_1", name: String = "shot.png", type: String = "image/png", issue: String = "ZIR-1", comment: String? = null, at: Long = 1) =
        IssueFile(id = id, issueKey = issue, commentId = comment, name = name, size = 10, type = type, sha256 = "", by = "h", at = at)

    @Test
    fun `the address of a file ends in its own name, escaped, with parentheses spelled out`() {
        assertEquals("/api/files/a_1/my%20shot%20%281%29.png", fileHref(file(name = "my shot (1).png")))
    }

    @Test
    fun `a Markdown address names a file only when it is the server's own relative address`() {
        assertEquals("a_ef1a8a4c6ae9", fileIdOfUrl("/api/files/a_ef1a8a4c6ae9/shot-one.png"))
        assertNull(fileIdOfUrl("https://evil.test/api/files/a_ef1a8a4c6ae9/x.png"))
        assertNull(fileIdOfUrl("/api/files/a_ef1a8a4c6ae9/x.png?x=1"))
        assertNull(fileIdOfUrl("/api/files/not-an-id/x.png"))
    }

    @Test
    fun `the server's type decides what is shown, and the extension only when there is no type`() {
        assertEquals(MediaKind.Image, mediaKind(file(type = "image/webp")))
        assertEquals(MediaKind.Video, mediaKind(file(name = "a.bin", type = "video/quicktime")))
        assertNull(mediaKind(file(name = "a.png", type = "application/pdf")))
        assertNull(mediaKind(file(name = "image.svg", type = "image/svg+xml")))
        assertEquals(MediaKind.Video, mediaKind(file(name = "clip.MOV", type = "")))
        assertNull(mediaKind(file(name = "notes.txt", type = "")))
    }

    @Test
    fun `a HEIC photo on the phone is a picture, and one the server stored as it came is a file`() {
        assertEquals(MediaKind.Image, mediaKind("image/heic", "IMG_0001.HEIC"))
        assertEquals(MediaKind.Image, mediaKind("image/heif", "photo"))
        listOf("a.heic", "a.heif", "a.HIF").forEach { assertEquals(MediaKind.Image, mediaKind("", it)) }
        assertNull(mediaKind(file(name = "IMG_0001.heic", type = "application/octet-stream")))
    }

    @Test
    fun `sizes read in the largest unit that fits`() {
        assertEquals("0 B", formatSize(0))
        assertEquals("1023 B", formatSize(1023))
        assertEquals("1.5 KB", formatSize(1536))
        assertEquals("12 KB", formatSize(12 * 1024 + 200))
        assertEquals("3.2 MB", formatSize((3.2 * 1024 * 1024).toLong()))
    }

    @Test
    fun `a file goes in a text as a picture or video in place and anything else as a link`() {
        assertEquals("![shot.png](/api/files/a_1/shot.png)", fileMarkdown(file()))
        assertEquals("[a  b .pdf](/api/files/a_2/a%20%5Bb%5D.pdf)", fileMarkdown(file(id = "a_2", name = "a [b].pdf", type = "application/pdf")))
    }

    @Test
    fun `an issue lists its own files oldest first, without those held for a comment still being written`() {
        val files = listOf(
            file(id = "a_b", at = 2),
            file(id = "a_a", at = 2),
            file(id = "a_c", at = 1),
            file(id = "a_other", issue = "ZIR-2"),
            file(id = "a_held"),
            file(id = "a_sent", comment = "c1", at = 3),
        ).associateBy { it.id }
        assertEquals(listOf("a_c", "a_a", "a_b", "a_sent"), visibleFiles(files, "ZIR-1", held = setOf("a_held", "a_sent")).map { it.id })
    }

    @Test
    fun `the files a text points at are those it shows or links`() {
        val text = "![x](/api/files/a_1/x.png) and [doc](/api/files/a_2/doc.pdf) and [out](https://x.test/api/files/a_3/y.png)"
        assertEquals(setOf("a_1", "a_2"), referencedFileIds(text))
    }
}
