package com.uesteibar.zirkular.ui.icons

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class ZkAvatarTest {

    @Test
    fun `resolveAvatarMode prefers custom picture for both humans and agents`() {
        assertEquals(AvatarFallback.Picture, resolveAvatarMode(isAgent = true, hasDecodedPicture = true))
        assertEquals(AvatarFallback.Picture, resolveAvatarMode(isAgent = false, hasDecodedPicture = true))
    }

    @Test
    fun `resolveAvatarMode falls back to glyph for agents and initials for humans`() {
        assertEquals(AvatarFallback.AgentGlyph, resolveAvatarMode(isAgent = true, hasDecodedPicture = false))
        assertEquals(AvatarFallback.HumanInitials, resolveAvatarMode(isAgent = false, hasDecodedPicture = false))
    }

    @Test
    fun `decodeBase64DataUri decodes valid image data URIs and rejects invalid ones`() {
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val uri = "data:image/png;base64,${Base64.getEncoder().encodeToString(raw)}"
        assertArrayEquals(raw, decodeBase64DataUri(uri))

        assertNull(decodeBase64DataUri("https://example.test/a.png"))
        assertNull(decodeBase64DataUri("data:image/png,plain"))
        assertNull(decodeBase64DataUri("data:image/png;base64,"))
        assertNull(decodeBase64DataUri("data:image/png;base64,!!!not-base64!!!"))
    }
}
