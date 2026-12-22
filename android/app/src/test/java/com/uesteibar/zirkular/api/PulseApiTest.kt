package com.uesteibar.zirkular.api

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PulseApiTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient(), onUnauthorized = {})
    private lateinit var credentials: Credentials

    @Before
    fun start() {
        server.start()
        credentials = Credentials(server.url("/").toString().trimEnd('/'), "zkd_secret", "acme")
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    /** With fields the phone does not read, and one that no server sends today. */
    private val answer = """
        {
          "workspace": "acme", "since": 1000, "until": 2000, "tz": "Europe/Madrid", "mood": "calm",
          "period": {"id": "24h", "text": "last 24 hours"},
          "periods": [{"id": "7d", "since": 500, "text": "Last 7 days"}],
          "selected": {"projects": ["p_1"], "members": []},
          "choices": {
            "projects": [{"id": "p_1", "key": "WEB", "name": "Website", "finished": 2}],
            "members": [{"id": "m_1", "name": "Lark", "finished": 2}],
            "all_projects": 3, "everyone": 2, "everyone_label": "You and Lark"
          },
          "headline": {"text": "Everyone finished 2 issues.", "pieces": [
            {"text": "Everyone", "slot": "members"}, {"text": " finished "}, {"text": "2 issues", "issues": ["WEB-1", "WEB-2"], "tone": "warm"}, {"text": "."}
          ]},
          "members": [{
            "id": "m_1", "name": "Lark", "you": false, "last_at": null,
            "result": {"text": "finished 2 issues", "pieces": []},
            "facts": [{"kind": "blocked", "text": "Blocked", "pieces": [{"text": "Blocked"}]}],
            "finished": ["WEB-1", "WEB-2"], "in_progress": [], "in_review": [], "waiting": []
          }],
          "needs_you": [], "blocked": []
        }
    """.trimIndent()

    @Test
    fun `the Pulse is asked for with its filters and read past the fields it does not know`() = runTest {
        reply(200, answer)

        val pulse = api.pulse(credentials, PulseQuery("7d", "Europe/Madrid", projects = listOf("p_1", "p_2"), members = listOf("m_1")))

        val url = server.takeRequest().url
        assertEquals("/api/pulse", url.encodedPath)
        assertEquals(
            mapOf("since" to "7d", "tz" to "Europe/Madrid", "projects" to "p_1,p_2", "members" to "m_1", "workspace" to "acme"),
            url.queryParameterNames.associateWith { url.queryParameter(it) },
        )
        assertEquals(2000, pulse.until)
        assertEquals(PulseSelected(projects = listOf("p_1")), pulse.selected)
        assertEquals(PulseChoices(listOf(PulseChoice("p_1", "Website", 2)), listOf(PulseChoice("m_1", "Lark", 2)), allProjects = 3, everyone = 2, everyoneLabel = "You and Lark"), pulse.choices)
        assertEquals(PulsePiece("Everyone", slot = PulseSlot.MEMBERS), pulse.headline.pieces.first())
        assertEquals(PulsePiece("2 issues", issues = listOf("WEB-1", "WEB-2")), pulse.headline.pieces[2])
        assertNull(pulse.members.single().lastAt)
        assertEquals(PulseFactKind.BLOCKED, pulse.members.single().facts.single().kind)
    }

    @Test
    fun `an answer without the words for every member says Everyone`() = runTest {
        reply(200, answer.replace(""", "everyone_label": "You and Lark"""", ""))
        assertEquals("Everyone", api.pulse(credentials, PulseQuery("24h", "UTC")).choices.everyoneLabel)
    }

    @Test
    fun `a filter with no picks is not sent`() = runTest {
        reply(200, answer)
        api.pulse(credentials, PulseQuery("24h", "UTC"))
        assertEquals(setOf("since", "tz", "workspace"), server.takeRequest().url.queryParameterNames)
    }

    @Test
    fun `a server without the Pulse is told from one that does not know a picked id`() = runTest {
        val cases = mapOf(
            """{"error":{"code":"not_found","message":"no such endpoint"}}""" to true,
            "Not Found" to true,
            """{"error":{"code":"not_found","message":"member m_gone not found"}}""" to false,
        )
        for ((body, missing) in cases) {
            reply(404, body)
            val refused = runCatching { api.pulse(credentials, PulseQuery("24h", "UTC")) }.exceptionOrNull() as ApiException
            assertEquals(body, missing, refused.isMissingEndpoint)
        }
    }
}
