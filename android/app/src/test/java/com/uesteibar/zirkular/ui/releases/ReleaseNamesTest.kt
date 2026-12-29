package com.uesteibar.zirkular.ui.releases

import com.uesteibar.zirkular.releases.Release
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNamesTest {
    @Test
    fun `a release is named by the Android app, its version and its date`() {
        val release = Release(version = "0.15.0", date = "2026-12-29")
        assertEquals("Android app 0.15.0 · Dec 29", releaseTitle(release, LocalDate.of(2026, 12, 29)))
    }

    @Test
    fun `the card names the Android app and the version it is about`() {
        assertEquals("What’s new in Android app 0.15.0", cardKicker("0.15.0"))
    }
}
