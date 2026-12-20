package com.uesteibar.zirkular.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZkLargeTitleScaffoldTest {

    @Test
    fun `collapse progress is 0 at top and ramps linearly across header height`() {
        assertEquals(0f, largeTitleCollapseProgress(0, 0, 120), 0.001f)
        assertEquals(0.25f, largeTitleCollapseProgress(0, 30, 120), 0.001f)
        assertEquals(0.5f, largeTitleCollapseProgress(0, 60, 120), 0.001f)
        assertEquals(1f, largeTitleCollapseProgress(0, 120, 120), 0.001f)
        assertEquals(1f, largeTitleCollapseProgress(0, 180, 120), 0.001f)
    }

    @Test
    fun `collapse progress is 1 whenever item 0 has scrolled past top`() {
        assertEquals(1f, largeTitleCollapseProgress(1, 0, 120), 0.001f)
        assertEquals(1f, largeTitleCollapseProgress(5, 40, 120), 0.001f)
        assertEquals(1f, largeTitleCollapseProgress(1, 0, 0), 0.001f)
    }

    @Test
    fun `collapse progress stays 0 when header is not yet measured`() {
        assertEquals(0f, largeTitleCollapseProgress(0, 50, 0), 0.001f)
        assertEquals(0f, largeTitleCollapseProgress(0, -10, 120), 0.001f)
    }

    @Test
    fun `compact title stays hidden while kicker scrolls and fades in cleanly as big title passes`() {
        assertEquals(0f, compactTitleAlpha(0f), 0.001f)
        assertEquals(0f, compactTitleAlpha(0.50f), 0.001f)
        val mid = compactTitleAlpha(0.74f)
        assertTrue("Expected mid compact alpha in (0.3, 0.7), got $mid", mid in 0.3f..0.7f)
        assertEquals(1f, compactTitleAlpha(0.95f), 0.001f)
        assertEquals(1f, compactTitleAlpha(1f), 0.001f)
    }

    @Test
    fun `large title stays opaque at rest and fades out as it passes under top bar`() {
        assertEquals(1f, largeTitleAlpha(0f), 0.001f)
        assertEquals(1f, largeTitleAlpha(0.35f), 0.001f)
        val mid = largeTitleAlpha(0.625f)
        assertTrue("Expected mid large alpha in (0.3, 0.7), got $mid", mid in 0.3f..0.7f)
        assertEquals(0f, largeTitleAlpha(0.92f), 0.001f)
        assertEquals(0f, largeTitleAlpha(1f), 0.001f)
    }

    @Test
    fun `inline top bar backdrop is transparent at rest and opaque before compact title completes`() {
        assertEquals(0f, inlineTopBarBackdropAlpha(0f), 0.001f)
        assertEquals(0f, inlineTopBarBackdropAlpha(0.25f), 0.001f)
        assertEquals(1f, inlineTopBarBackdropAlpha(0.70f), 0.001f)
        assertEquals(1f, inlineTopBarBackdropAlpha(1f), 0.001f)
    }
}
