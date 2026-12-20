package com.uesteibar.zirkular.ui.projects

import com.uesteibar.zirkular.ui.icons.ZkIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `web/src/ui/projectIcons.test.ts`. */
class ProjectIconsTest {
    @Test
    fun everyIconExistsInZkIconsAndDefaultIsInSet() {
        val available = ZkIcons.all.map { it.first }.toSet()
        for (name in PROJECT_ICONS) {
            assertTrue("Missing icon in ZkIcons: $name", name in available)
        }
        assertEquals(56, PROJECT_ICONS.size)
        assertTrue(DEFAULT_PROJECT_ICON in PROJECT_ICONS)
    }

    @Test
    fun findsByNameAliasAndMultipleWords() {
        assertTrue("house" in findProjectIcons("home"))
        assertEquals(listOf("rocket"), findProjectIcons("rock"))
        assertEquals(listOf("plane"), findProjectIcons("travel plane"))
        assertEquals(listOf("flask-conical"), findProjectIcons("flask"))
    }

    @Test
    fun emptyQueryListsWholeSetAndMissReturnsEmpty() {
        assertEquals(PROJECT_ICONS, findProjectIcons("  "))
        assertEquals(emptyList<String>(), findProjectIcons("zzzz"))
    }
}
