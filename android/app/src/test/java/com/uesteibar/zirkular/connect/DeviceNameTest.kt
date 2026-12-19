package com.uesteibar.zirkular.connect

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNameTest {
    @Test
    fun `names a device the way people say it`() {
        assertEquals("Pixel 10 Pro", deviceName("Google", "Pixel 10 Pro"))
        assertEquals("Samsung SM-S928B", deviceName("samsung", "SM-S928B"))
        assertEquals("OnePlus CPH2581", deviceName("OnePlus", "OnePlus CPH2581"))
        assertEquals("Fairphone FP5", deviceName("Fairphone", "FP5"))
    }

    @Test
    fun `falls back to a plain name when the build says nothing`() {
        assertEquals("Android phone", deviceName("", " "))
        assertEquals("Nokia", deviceName("nokia", ""))
    }
}
