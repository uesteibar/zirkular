package com.uesteibar.zirkular.ui.workspaces

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceSlugTest {
    @Test
    fun `the address follows the name in letters an address can hold`() {
        val cases = mapOf(
            "My Home" to "my-home",
            "  Café  Müller & Söhne " to "cafe-muller-sohne",
            "R2-D2" to "r2-d2",
            "日本" to "",
            "a".repeat(40) to "a".repeat(32),
            "Garden!" to "garden",
        )

        cases.forEach { (name, slug) -> assertEquals(slug, suggestSlug(name)) }
    }

    @Test
    fun `while it is typed, a hyphen at the end waits for the next letter`() {
        assertEquals("my-", cleanSlug("My "))
        assertEquals("my-home", cleanSlug("my-Home"))
    }

    @Test
    fun `an address the server would refuse is told before it is sent`() {
        listOf("home", "my-home", "r2", "a".repeat(32)).forEach { assertNull(it, slugProblem(it)) }
        listOf("a", "-home", "home-", "a".repeat(33), "api", "login").forEach { assertNotNull(it, slugProblem(it)) }
    }
}
