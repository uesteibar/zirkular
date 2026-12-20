package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.MoveBody
import com.uesteibar.zirkular.replica.SetTo
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WriteApiTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private lateinit var creds: Credentials

    @Before
    fun start() {
        server.start()
        creds = Credentials(server.url("/").toString().trimEnd('/'), "zkd_tok")
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String = """{"events":[]}""") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun takeJson() = server.takeRequest().let { req ->
        val raw = req.body?.utf8().orEmpty()
        req to if (raw.isBlank()) null else Json.parseToJsonElement(raw).jsonObject
    }

    @Test
    fun issuePatchDistinguishesAbsentFromExplicitNull() = runTest {
        reply(200)

        api.updateIssue(
            creds,
            "ZIR-12",
            IssuePatch(
                title = "Renamed",
                assigneeId = SetTo(null), // explicit null clears assignee
                epicId = SetTo("e_1"),
                // dueDate and complexity left null -> must be omitted from JSON
                addLinks = listOf(LinkArg(LinkRelation.BLOCKS, "ZIR-13")),
            ),
        )

        val (req, body) = takeJson()
        assertEquals("PATCH", req.method)
        assertEquals("/api/issues/ZIR-12", req.target)
        assertEquals("Bearer zkd_tok", req.headers["Authorization"])
        assertEquals("Renamed", body!!["title"]!!.jsonPrimitive.content)
        assertTrue("assignee_id must be present when clearing", "assignee_id" in body)
        assertEquals(JsonNull, body["assignee_id"])
        assertEquals("e_1", body["epic_id"]!!.jsonPrimitive.content)
        assertFalse("due_date must be omitted when untouched", "due_date" in body)
        assertFalse("complexity must be omitted when untouched", "complexity" in body)
        assertEquals("blocks", body["add_links"]!!.jsonArray[0].jsonObject["relation"]!!.jsonPrimitive.content)
        assertEquals("ZIR-13", body["add_links"]!!.jsonArray[0].jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test
    fun moveCommentPauseResumeAndClaimReleaseHitExpectedRoutes() = runTest {
        repeat(5) { reply(200) }

        api.moveIssue(creds, "ZIR-1", MoveBody(status = "waiting", before = "ZIR-2", note = "Waiting on design"))
        api.comment(creds, "ZIR-1", "Looks good", attachments = listOf("f_1"), replyTo = "c_1")
        api.pauseIssue(creds, "ZIR-1")
        api.resumeIssue(creds, "ZIR-1")
        api.releaseClaim(creds, "ZIR-1")

        val (r1, b1) = takeJson()
        assertEquals("POST", r1.method)
        assertEquals("/api/issues/ZIR-1/move", r1.target)
        assertEquals("waiting", b1!!["status"]!!.jsonPrimitive.content)
        assertEquals("ZIR-2", b1["before"]!!.jsonPrimitive.content)
        assertEquals("Waiting on design", b1["note"]!!.jsonPrimitive.content)

        val (r2, b2) = takeJson()
        assertEquals("POST", r2.method)
        assertEquals("/api/issues/ZIR-1/comments", r2.target)
        assertEquals("Looks good", b2!!["body"]!!.jsonPrimitive.content)
        assertEquals("f_1", b2["attachments"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("c_1", b2["reply_to"]!!.jsonPrimitive.content)

        val (r3, _) = takeJson()
        assertEquals("POST", r3.method)
        assertEquals("/api/issues/ZIR-1/pause", r3.target)

        val (r4, _) = takeJson()
        assertEquals("POST", r4.method)
        assertEquals("/api/issues/ZIR-1/resume", r4.target)

        val (r5, _) = takeJson()
        assertEquals("DELETE", r5.method)
        assertEquals("/api/issues/ZIR-1/claim", r5.target)
    }

    @Test
    fun requestAnswerReopenResolveHitExpectedRoutes() = runTest {
        val reqJson = """{"request":{"id":"r_1","issue_key":"ZIR-1","from":"a_1","to":"m_1","title":"Pick","state":"answered","created_at":1000},"events":[]}"""
        repeat(3) { reply(200, reqJson) }

        api.answerRequest(creds, "r_1", AnswerDraft(values = buildJsonObject { put("b1", "yes") }, words = "go ahead"))
        api.reopenRequest(creds, "r_1")
        api.resolveRequest(creds, "r_1", ResolveRequestBody(outcome = ResolveOutcome.WITHDRAWN, note = "no longer needed"))

        val (r1, b1) = takeJson()
        assertEquals("/api/requests/r_1/answer", r1.target)
        assertEquals("yes", b1!!["values"]!!.jsonObject["b1"]!!.jsonPrimitive.content)
        assertEquals("go ahead", b1["words"]!!.jsonPrimitive.content)

        val (r2, _) = takeJson()
        assertEquals("/api/requests/r_1/reopen", r2.target)

        val (r3, b3) = takeJson()
        assertEquals("/api/requests/r_1/resolve", r3.target)
        assertEquals("withdrawn", b3!!["outcome"]!!.jsonPrimitive.content)
        assertEquals("no longer needed", b3["note"]!!.jsonPrimitive.content)
    }

    @Test
    fun fileUploadSendsRawBytesAndContentTypeAndEncodesName() = runTest {
        reply(
            201,
            """{"file":{"id":"f_1","issue_key":"ZIR-1","name":"my notes.txt","size":5,"type":"text/plain","sha256":"abc","by":"m_1","at":1000},"events":[]}""",
        )

        val uploaded = api.uploadFile(creds, "ZIR-1", "my notes.txt", "text/plain", "hello".toByteArray())

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/issues/ZIR-1/files?name=my%20notes.txt", req.target)
        assertTrue(req.headers["Content-Type"]!!.startsWith("text/plain"))
        assertEquals("hello", req.body!!.utf8())
        assertEquals("f_1", uploaded.file.id)
    }

    @Test
    fun pendingUploadReadsAFileThatBelongsToNoIssueYet() = runTest {
        reply(
            201,
            """{"file":{"id":"a_1","name":"pic.png","size":5,"type":"image/png","sha256":"abc","by":"m_1","at":1000,"url":"/api/files/a_1/pic.png","markdown":"![pic.png](/api/files/a_1/pic.png)"},"events":[]}""",
        )

        val uploaded = api.uploadPendingFile(creds, "pic.png", "image/png", "bytes".toByteArray())

        assertEquals("/api/files?name=pic.png", server.takeRequest().target)
        assertEquals("a_1", uploaded.file.id)
        assertEquals("image/png", uploaded.file.type)
        assertEquals("", uploaded.file.issueKey)
    }

    @Test
    fun epicsLabelsAndProjectsHitExpectedRoutes() = runTest {
        reply(201, """{"epic":{"id":"e_1","project_id":"p_1","name":"Sync","created_at":1000},"events":[]}""")
        reply(200)
        reply(201)
        reply(201, """{"project":{"id":"p_2","key":"MOB","name":"Mobile","next_number":1,"created_at":1000},"events":[]}""")
        reply(200)

        val epic = api.createEpic(creds, "p_1", "Sync", "Core sync")
        api.updateEpic(creds, "e_1", EpicPatch(archived = true))
        api.createLabel(creds, "android")
        val project = api.createProject(creds, "Mobile", "MOB")
        api.updateProject(creds, "p_2", ProjectPatch(name = "Android", icon = "smartphone"))

        assertEquals("e_1", epic.epic.id)
        assertEquals("MOB", project.project.key)
        assertEquals("/api/projects/p_1/epics", server.takeRequest().target)
        assertEquals("/api/epics/e_1", server.takeRequest().target)
        assertEquals("/api/labels", server.takeRequest().target)
        assertEquals("/api/projects", server.takeRequest().target)
        assertEquals("/api/projects/p_2", server.takeRequest().target)
    }
}
