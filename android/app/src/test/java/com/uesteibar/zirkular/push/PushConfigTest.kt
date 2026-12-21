package com.uesteibar.zirkular.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushConfigTest {
    private val full = PushConfig(
        projectId = "p",
        applicationId = "1:1:android:a",
        apiKey = "k",
        senderId = "1",
        relayUrl = "https://relay.example.test",
    )

    @Test
    fun `a build with the Firebase values and a relay can push`() {
        assertTrue(full.available)
    }

    @Test
    fun `a build missing any one value cannot push`() {
        assertFalse(full.copy(projectId = "").available)
        assertFalse(full.copy(applicationId = " ").available)
        assertFalse(full.copy(apiKey = "").available)
        assertFalse(full.copy(senderId = "").available)
        assertFalse(full.copy(relayUrl = "").available)
    }

    @Test
    fun `a relay address does not end in a slash`() {
        assertEquals("https://relay.example.test", full.copy(relayUrl = "https://relay.example.test/").relayBase)
    }

    @Test
    fun `the section tells a build without push from a phone without Play services`() {
        assertEquals(PushSection.Unavailable, PushSection.of(full.copy(relayUrl = ""), playServices = false, permissionGranted = true, refused = false, enabled = false))
        assertEquals(PushSection.NoPlayServices, PushSection.of(full, playServices = false, permissionGranted = true, refused = false, enabled = true))
    }

    @Test
    fun `a refused or revoked permission shows how to allow it, otherwise on or off`() {
        assertEquals(PushSection.Denied, PushSection.of(full, true, permissionGranted = false, refused = true, enabled = false))
        assertEquals(PushSection.Denied, PushSection.of(full, true, permissionGranted = false, refused = false, enabled = true))
        assertEquals(PushSection.Off, PushSection.of(full, true, permissionGranted = false, refused = false, enabled = false))
        assertEquals(PushSection.Off, PushSection.of(full, true, permissionGranted = true, refused = true, enabled = false))
        assertEquals(PushSection.On, PushSection.of(full, true, permissionGranted = true, refused = false, enabled = true))
    }
}
