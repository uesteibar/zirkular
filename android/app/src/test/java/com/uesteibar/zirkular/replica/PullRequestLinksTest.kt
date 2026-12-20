package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PullRequestLinksTest {
    private val canonical = "https://github.com/uesteibar/zirkular/pull/12"

    @Test
    fun `the GitHub forms of one pull request are spelled the same way`() {
        listOf(
            canonical,
            "  http://www.GitHub.com/uesteibar/zirkular/pull/12/files?diff=split#top ",
            "https://github.com/uesteibar/zirkular/pull/12/",
        ).forEach { assertEquals(canonical, normalizePullRequest(it)) }
    }

    @Test
    fun `other links keep host and path without fragment and trailing slash`() {
        assertEquals("https://gitlab.com/group/sub/proj/-/merge_requests/7", normalizePullRequest("HTTPS://GitLab.com/group/sub/proj/-/merge_requests/7/#note_1"))
        assertEquals("http://git.example.org:3000/o/r/pulls/3", normalizePullRequest("http://git.example.org:3000/o/r/pulls/3"))
        assertEquals("https://gerrit.example.org/c/x/+/9?tab=1", normalizePullRequest("https://gerrit.example.org/c/x/+/9?tab=1"))
    }

    @Test
    fun `what is not a pull request link is refused`() {
        listOf(
            "", "uesteibar/zirkular#12", "ftp://github.com/o/r/pull/1", "javascript:alert(1)", "https://", "https://example.com",
            "https://user:pw@example.com/o/r/pull/1", "https://github.com/o/r/issues/12", "https://github.com/o/r/pull/abc",
            "https://example.com/${"a".repeat(500)}",
        ).forEach { assertNull(it, normalizePullRequest(it)) }
    }

    @Test
    fun `a paste is told apart before anything is sent`() {
        val other = "https://github.com/o/r/pull/2"
        assertEquals(NOT_A_PULL_REQUEST, pullRequestProblem(emptyList(), "nope"))
        assertEquals(ALREADY_LINKED, pullRequestProblem(listOf(canonical), "http://www.github.com/uesteibar/zirkular/pull/12/files"))
        assertNull(pullRequestProblem(listOf(canonical), other))
        val full = (1..MAX_PULL_REQUESTS).map { "https://github.com/o/r/pull/$it" }
        assertEquals(TOO_MANY_PULL_REQUESTS, pullRequestProblem(full, "https://github.com/o/r/pull/99"))
    }
}
