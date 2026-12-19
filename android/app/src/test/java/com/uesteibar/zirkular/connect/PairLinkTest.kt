package com.uesteibar.zirkular.connect

import org.junit.Assert.assertEquals
import org.junit.Test

class PairLinkTest {
    private fun ok(server: String, code: String) = PairLink.Parsed.Ok(PairLink(server, code))

    @Test
    fun `reads the server and code of a pair link`() {
        assertEquals(
            ok("http://zk.example.test:4000", "K7Q2-9XPM"),
            PairLink.parse("zirkular://pair?server=http%3A%2F%2Fzk.example.test%3A4000&code=K7Q2-9XPM"),
        )
    }

    @Test
    fun `keeps a server path and drops its trailing slash`() {
        assertEquals(ok("https://example.test/zk", "abc"), PairLink.parse("zirkular://pair?code=abc&server=https%3A%2F%2Fexample.test%2Fzk%2F"))
    }

    @Test
    fun `turns down a link without a server or a code`() {
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.MissingServer), PairLink.parse("zirkular://pair?code=abc"))
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.MissingCode), PairLink.parse("zirkular://pair?server=http%3A%2F%2Fhost"))
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.MissingCode), PairLink.parse("zirkular://pair?server=http%3A%2F%2Fhost&code=%20"))
    }

    @Test
    fun `turns down a link for another app or action`() {
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.NotAPairLink), PairLink.parse("https://pair?server=http%3A%2F%2Fhost&code=abc"))
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.NotAPairLink), PairLink.parse("zirkular://login?server=http%3A%2F%2Fhost&code=abc"))
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.NotAPairLink), PairLink.parse("not a link at all"))
    }

    @Test
    fun `turns down a server that is not http or https`() {
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.BadServer), PairLink.parse("zirkular://pair?server=ftp%3A%2F%2Fhost&code=abc"))
        assertEquals(PairLink.Parsed.Invalid(PairLink.Problem.BadServer), PairLink.parse("zirkular://pair?server=host-without-scheme&code=abc"))
    }
}
