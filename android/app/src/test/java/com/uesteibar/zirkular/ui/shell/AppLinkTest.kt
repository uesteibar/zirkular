package com.uesteibar.zirkular.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLinkTest {
    @Test
    fun `a link names the workspace, or means the one that is open`() {
        val links = mapOf(
            "zirkular://issue/ZIR-12" to AppLink(null, LinkTarget.Issue("ZIR-12")),
            "zirkular://request/r_9f2" to AppLink(null, LinkTarget.Request("r_9f2")),
            "zirkular://daily" to AppLink(null, LinkTarget.Screen(ShellLink.Daily)),
            "zirkular://new-issue" to AppLink(null, LinkTarget.Screen(ShellLink.NewIssueToday)),
            "zirkular://w/home" to AppLink("home", LinkTarget.Workspace),
            "zirkular://w/home/issue/ZIR-12" to AppLink("home", LinkTarget.Issue("ZIR-12")),
            "zirkular://w/home/request/r_9f2" to AppLink("home", LinkTarget.Request("r_9f2")),
            "zirkular://w/home/project/p_4c1" to AppLink("home", LinkTarget.Project("p_4c1")),
            "zirkular://w/home/project/p_4c1/view/v_3f9" to AppLink("home", LinkTarget.View("p_4c1", "v_3f9")),
            "zirkular://w/home/compose" to AppLink("home", LinkTarget.Screen(ShellLink.NewIssue)),
        )

        assertEquals(links, links.mapValues { AppLink.parse(it.key) })
        assertEquals(links.keys.toList(), links.values.map { it.text })
    }

    @Test
    fun `a request id with a slash or a space in it survives the link`() {
        val link = AppLink("home", LinkTarget.Request("a/b c+d"))

        assertEquals(link, AppLink.parse(link.text))
    }

    @Test
    fun `what is not a link to a page is left to whoever reads the others`() {
        val others = listOf(
            "zirkular://pair?server=http%3A%2F%2Fx&code=y",
            "https://example.com/issue/ZIR-12",
            "zirkular://issue",
            "zirkular://issue/",
            "zirkular://w",
            "zirkular://w/home/nowhere",
            "zirkular://w/home/issue",
            "zirkular://w/home/issue/ZIR-12/more",
            "zirkular://w/home/issue/ZIR-12/view/v_3f9",
            "zirkular://w/home/project/p_4c1/view/",
            "not a link",
            "",
        )

        others.forEach { assertNull(it, AppLink.parse(it)) }
    }
}
