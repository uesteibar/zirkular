package com.uesteibar.zirkular.api

import com.uesteibar.zirkular.replica.SetTo
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The client side of the recurrence routes, held to the wire shapes of ZIR-172. */
class RecurrenceApiTest {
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

    private fun reply(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun takeJson() = server.takeRequest().let { req ->
        val raw = req.body?.utf8().orEmpty()
        req to if (raw.isBlank()) null else Json.parseToJsonElement(raw).jsonObject
    }

    @Test
    fun `a preview sends the text and zone and reads the sentence and the next periods`() = runTest {
        reply(200, """{"rule":"FREQ=DAILY","rule_kind":"rrule","sentence":"Every day at 09:00","tz":"Europe/Madrid","next":[1,2,3,4,5]}""")

        val preview = api.previewRecurrence(creds, RecurrencePreviewBody(text = "every day at 9", tz = "Europe/Madrid"))

        val (req, body) = takeJson()
        assertEquals("POST", req.method)
        assertEquals("/api/recurrences/preview", req.target)
        assertEquals("every day at 9", body!!["text"]!!.jsonPrimitive.content)
        assertEquals("Europe/Madrid", body["tz"]!!.jsonPrimitive.content)
        assertFalse(body.containsKey("starts_at"))
        assertEquals(RecurrencePreview("FREQ=DAILY", "rrule", "Every day at 09:00", "Europe/Madrid", listOf(1L, 2, 3, 4, 5)), preview)
    }

    @Test
    fun `a rule the server cannot read comes back as the teaching error`() = runTest {
        reply(400, """{"error":{"code":"invalid_rule","message":"could not understand \"whenever\"."}}""")

        try {
            api.previewRecurrence(creds, RecurrencePreviewBody(text = "whenever"))
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(400, e.status)
            assertEquals("could not understand \"whenever\".", e.message)
        }
    }

    @Test
    fun `creating from an issue sends only what it was given, and reads the recurrence and its events`() = runTest {
        reply(201, """{"recurrence":$READ,"events":[{"seq":7,"at":1000,"actor":"u1","kind":"recurrence.created","payload":{"id":"rec1"}}]}""")

        val created = api.createRecurrence(creds, "p 1", NewRecurrence(text = "every weekday at 9", title = "Report", fromIssue = "ZIR-4"))

        val (req, body) = takeJson()
        assertEquals("/api/projects/p%201/recurrences", req.target)
        assertEquals(setOf("text", "title", "from_issue"), body!!.keys)
        assertEquals("rec1", created.recurrence.id)
        assertEquals(2, created.recurrence.queued)
        assertEquals("ZIR-9", created.recurrence.openCopy)
        assertEquals(1797926400000L, created.recurrence.nextAt)
        assertEquals("Report", created.recurrence.template.title)
        assertEquals(7L, created.events.single().seq)
    }

    @Test
    fun `an answer without events reads as none`() = runTest {
        reply(200, """{"recurrence":$READ}""")

        assertTrue(api.restoreRecurrence(creds, "rec1").events.isEmpty())
        assertEquals("/api/recurrences/rec1/restore", server.takeRequest().target)
    }

    @Test
    fun `a patch sends only the fields that change, and an explicit null clears one`() = runTest {
        reply(200, """{"recurrence":$READ,"events":[]}""")

        api.updateRecurrence(creds, "rec1", RecurrencePatch(text = "every monday", assigneeId = SetTo(null), labels = listOf("ops"), paused = true))

        val (req, body) = takeJson()
        assertEquals("PATCH", req.method)
        assertEquals("/api/recurrences/rec1", req.target)
        assertEquals(setOf("text", "assignee_id", "labels", "paused"), body!!.keys)
        assertEquals(JsonNull, body["assignee_id"])
        assertEquals("ops", body["labels"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("true", body["paused"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a delete reads nothing of its bare answer`() = runTest {
        reply(200, "")

        api.deleteRecurrence(creds, "rec1")

        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/api/recurrences/rec1", req.target)
    }

    @Test
    fun `the list, the detail with its copies, and the periods to come`() = runTest {
        reply(200, """{"recurrences":[$READ]}""")
        reply(200, """{"recurrence":$READ,"copies":[{"key":"ZIR-9","title":"Report","status":"todo","due_date":"2026-12-21","occurrence_at":1797926400000},{"key":"ZIR-4","title":"Report","status":"done","due_date":null,"occurrence_at":null}]}""")
        reply(200, """{"occurrences":[{"recurrence_id":"rec1","project_id":"p1","at":1797926400000,"day":"2026-12-22","title":"Report","assignee_id":null,"queued":false}]}""")

        assertEquals("rec1", api.recurrences(creds, "p1").single().id)
        assertEquals("/api/projects/p1/recurrences", server.takeRequest().target)

        val detail = api.recurrence(creds, "rec1")
        assertEquals("/api/recurrences/rec1", server.takeRequest().target)
        assertEquals(listOf("ZIR-9", "ZIR-4"), detail.copies.map { it.key })
        assertNull(detail.copies[1].dueDate)

        val periods = api.occurrences(creds, "2026-12-21", "2026-12-27", projectId = "p1")
        assertEquals("/api/occurrences?from=2026-12-21&to=2026-12-27&project=p1", server.takeRequest().target)
        assertEquals(Occurrence("rec1", "p1", 1797926400000L, "2026-12-22", "Report", null, queued = false), periods.single())
    }

    @Test
    fun `the periods of every project leave the project out of the query`() = runTest {
        reply(200, """{"occurrences":[]}""")

        api.occurrences(creds, "2026-12-01", "2026-12-31")

        assertEquals("/api/occurrences?from=2026-12-01&to=2026-12-31", server.takeRequest().target)
    }

    private companion object {
        const val READ = """{"id":"rec1","project_id":"p1","text":"every weekday at 9","rule":"FREQ=WEEKLY","rule_kind":"rrule",
            "sentence":"Every weekday at 09:00","tz":"Europe/Madrid","starts_at":900,
            "template":{"title":"Report","description":"","labels":[],"assignee_id":null,"epic_id":null,"complexity":null},
            "paused":false,"maker_id":"u1","created_at":900,"updated_at":900,
            "open_copy":"ZIR-9","next_at":1797926400000,"queued":2,"ended":false}"""
    }
}
