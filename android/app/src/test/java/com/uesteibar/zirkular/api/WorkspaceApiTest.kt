package com.uesteibar.zirkular.api

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class WorkspaceApiTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private lateinit var base: String
    private lateinit var creds: Credentials

    @Before
    fun start() {
        server.start()
        base = server.url("/").toString().trimEnd('/')
        creds = Credentials(base, "zkd_tok", workspace = "home")
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun sent(): Triple<String, String, String> =
        server.takeRequest().let { Triple(it.method, it.target, it.body?.utf8().orEmpty()) }

    private val studio = Workspace("w_2", "studio", "Studio", WorkspaceRole.OWNER, listOf("m_1"))
    private val answer = """{"workspace":{"id":"w_2","slug":"studio","name":"Studio","role":"owner","owners":["m_1"]},"events":[]}"""

    @Test
    fun `a workspace is named in the path, whichever one is open`() = runTest {
        reply(201, answer)
        assertEquals(studio, api.createWorkspace(creds, name = "Studio", slug = "studio"))
        assertEquals(Triple("POST", "/api/workspaces", """{"name":"Studio","slug":"studio"}"""), sent())

        reply(200, answer)
        assertEquals(studio, api.updateWorkspace(creds, "shed", name = "Studio", slug = "studio"))
        assertEquals(Triple("PATCH", "/api/workspaces/shed", """{"name":"Studio","slug":"studio"}"""), sent())

        reply(204)
        api.deleteWorkspace(creds, "studio")
        assertEquals(Triple("DELETE", "/api/workspaces/studio", ""), sent())

        reply(201, answer)
        assertEquals(studio, api.restoreWorkspace(creds, "studio"))
        assertEquals("/api/workspaces/studio/restore", sent().second)

        reply(200, answer)
        assertEquals(studio, api.setWorkspaceRole(creds, "studio", "m_2", WorkspaceRole.OWNER))
        assertEquals(Triple("PATCH", "/api/workspaces/studio/members/m_2", """{"role":"owner"}"""), sent())

        reply(200, """{"member":{"id":"m_2","kind":"human","name":"Bo","short":"bo","avatar":"BO","created_at":1},"events":[]}""")
        api.removeFromWorkspace(creds, "studio", "m_2")
        assertEquals(Triple("DELETE", "/api/workspaces/studio/members/m_2", ""), sent())
    }

    @Test
    fun `a transfer leaves the open workspace, and the members asked for are the target's`() = runTest {
        reply(200, """[{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1}]""")
        assertEquals(listOf("m_1"), api.membersOf(creds, "studio").map { it.id })
        assertEquals("/api/members?workspace=studio", sent().second)

        reply(201, """{"project":{},"events":[]}""")
        api.transferProject(creds, "p_1", to = "studio")
        assertEquals(Triple("POST", "/api/projects/p_1/transfer?workspace=home", """{"to":"studio"}"""), sent())
    }

    @Test
    fun `signing up needs no session, and answers which workspace to open`() = runTest {
        reply(200, """{"open":true}""")
        assertEquals(true, api.signupOpen(base))
        assertEquals("/api/signup", sent().second)

        reply(201, """{"id":"m_1","kind":"human","name":"Ada","short":"ada","avatar":"AL","created_at":1,"workspaces":[],"workspace":"ada"}""")
        assertEquals("ada", api.signUp(base, name = "Ada", email = "ada@example.com", password = "correct horse"))
        assertEquals(
            Triple("POST", "/api/signup", """{"name":"Ada","email":"ada@example.com","password":"correct horse"}"""),
            sent(),
        )
    }
}
