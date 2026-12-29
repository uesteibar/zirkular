package com.uesteibar.zirkular.ui.inbox

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionLogicTest {
    private fun makeRequest(blocksJson: String, appJson: String? = null) = AgentRequest(
        id = "req-1",
        issueKey = "ZIR-1",
        from = "tenex",
        to = "ada",
        title = "Pick one",
        app = appJson?.let { Json.parseToJsonElement(it).jsonObject },
        blocks = Json.parseToJsonElement(blocksJson).jsonArray,
        state = AgentRequest.PENDING,
        createdAt = 1_000L,
    )

    @Test
    fun parsesEveryBlockTypeFromDecisionRs() {
        val json = """
        [
          {"type":"text","text":"Hello **world**"},
          {"type":"image","attachment":"att-img","caption":"Chart"},
          {"type":"compare","a":{"label":"Before","attachment":"att-a"},"b":{"label":"After","attachment":"att-b"},"caption":"Phone"},
          {"type":"demo","attachment":"att-demo","title":"Release notes","frame":"phone","caption":"v2.3"},
          {"type":"choice","id":"c1","label":"Choose","options":[{"id":"1","label":"One"},{"id":"2","label":"Two","recommended":true,"detail":"Best"}]},
          {"type":"multi","id":"m1","label":"Exempt","min":1,"max":2,"options":[{"id":"a","label":"A","recommended":true},{"id":"b","label":"B"}]},
          {"type":"number","id":"n1","label":"Limit","unit":"req/min","min":30,"max":600,"step":10,"suggested":120},
          {"type":"range","id":"r1","label":"Burst","unit":"s","min":1,"max":60,"step":1,"suggested":[5,15]},
          {"type":"variants","id":"v1","label":"Direction","options":[{"id":"va","label":"A","image":"att-va"},{"id":"vb","label":"B","demo":"att-vb","frame":"phone","recommended":true}]},
          {"type":"free_text","id":"f1","label":"Copy","placeholder":"Write here"},
          {"type":"approval","id":"ap1","label":"Deploy"},
          {"type":"draft","id":"dr1","label":"Send email","text":"Hi Dana","format":"email","meta":[{"label":"To","value":"dana@acme.com"},{"label":"Subject","value":"Re: Renewal"}]}
        ]
        """.trimIndent()
        val req = makeRequest(json)
        val blocks = req.parsedBlocks()
        assertEquals(12, blocks.size)
        assertEquals(4, viewBlocks(req).size)
        assertEquals(8, answerBlocks(req).size)

        val demo = blocks[3] as DecisionBlock.Demo
        assertEquals(DemoFrame.Phone, demo.frame)

        val num = blocks[6] as DecisionBlock.Number
        assertEquals(120.0, num.suggested!!, 0.0)

        val range = blocks[7] as DecisionBlock.Range
        assertEquals(5.0 to 15.0, range.suggested)

        val draft = blocks[11] as DecisionBlock.Draft
        assertEquals(DraftFormat.Email, draft.format)
        assertEquals(2, draft.meta.size)
        assertEquals("dana@acme.com", draft.meta[0].value)

        val media = mediaOf(req)
        // image + compare + demo + 2 variants = 5 media items (recommended variant first)
        assertEquals(5, media.size)
        assertEquals("o:v1:vb", media[3].key)
        assertTrue(media[3] is MediaItem.Demo)
        assertEquals("o:v1:va", media[4].key)
        assertTrue(media[4] is MediaItem.Image)
    }

    /** The server numbers the options of each block when the agent names none, so both questions have a 1 and a 2. */
    @Test
    fun theOptionsOfTwoQuestionsWithTheSameIdsAreToldApart() {
        val req = makeRequest(
            """
            [
              {"type":"variants","id":"page","options":[{"id":"1","label":"Page 1","image":"page-1"},{"id":"2","label":"Page 2","image":"page-2"}]},
              {"type":"variants","id":"logo","options":[{"id":"1","label":"Logo 1","image":"logo-1"},{"id":"2","label":"Logo 2","image":"logo-2"}]}
            ]
            """.trimIndent(),
        )
        val media = mediaOf(req)
        assertEquals(listOf("Page 1", "Page 2", "Logo 1", "Logo 2"), media.map { it.label })

        // As the page opens it, by its key, and as "Pick" in the viewer answers it.
        val opened = media.first { it.key == OptionRef("logo", "2").mediaKey }
        assertEquals("Logo 2", opened.label)
        val picked = initialDraft(req).picking(opened.option!!)
        assertEquals(mapOf("logo" to BlockValue.Variants("2")), picked.values)
        assertEquals(listOf("Logo 2"), media.filter { picked.hasPicked(it.option!!) }.map { it.label })
        assertEquals(listOf("Page 1", "Logo 2"), media.filter { picked.picking(OptionRef("page", "1")).hasPicked(it.option!!) }.map { it.label })
    }

    @Test
    fun initialDraftBlockersAndWirePayload() {
        val req = makeRequest(
            """
            [
              {"type":"number","id":"rpm","unit":"req/min","min":30,"max":600,"step":10,"suggested":120},
              {"type":"range","id":"burst","unit":"s","min":1,"max":60,"step":1,"suggested":[5,15]},
              {"type":"multi","id":"exempt","min":1,"max":3,"options":[{"id":"h","label":"Health"},{"id":"w","label":"Webhooks"}]},
              {"type":"free_text","id":"copy"}
            ]
            """.trimIndent(),
        )
        val d0 = initialDraft(req)
        assertEquals(BlockValue.Number(120.0), d0.values["rpm"])
        assertEquals(BlockValue.Range(5.0, 15.0), d0.values["burst"])
        assertEquals(listOf("exempt", "copy"), blockers(req, d0))
        assertFalse(liveSummary(req, d0).ready)
        assertEquals("Pick at least 1", liveSummary(req, d0).text)

        val dMultiOnly = d0.copy(
            values = d0.values + mapOf(
                "rpm" to BlockValue.Number(130.0),
                "exempt" to BlockValue.Multi(listOf("h", "w")),
            ),
        )
        assertEquals(listOf("copy"), blockers(req, dMultiOnly))
        assertEquals(LiveSummary("Write your answer", ready = false), liveSummary(req, dMultiOnly))

        val d1 = dMultiOnly.copy(
            values = dMultiOnly.values + mapOf(
                "exempt" to BlockValue.Multi(listOf("w", "h")),
                "copy" to BlockValue.FreeText("  Slow down  "),
            ),
        )
        assertTrue(blockers(req, d1).isEmpty())
        assertEquals(
            LiveSummary("130 req/min · 5 s–15 s · Health, Webhooks · Slow down", ready = true),
            liveSummary(req, d1),
        )

        val apiDraft = toApiAnswerDraft(req, d1)
        assertNull(apiDraft.words)
        // Number serialized as integer 130, not 130.0
        assertEquals("130", apiDraft.values["rpm"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        // Multi preserves option order as listed in block ("h", "w")
        val exemptOpts = apiDraft.values["exempt"]!!.jsonObject["options"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("h", "w"), exemptOpts)
        assertEquals("Slow down", apiDraft.values["copy"]!!.jsonObject["text"]!!.jsonPrimitive.content)

        // Own words override controls on non-approval requests
        val dWords = d0.copy(words = "Use defaults from v1")
        assertTrue(blockers(req, dWords).isEmpty())
        assertEquals("Your own words", liveSummary(req, dWords).text)
        val wordsApi = toApiAnswerDraft(req, dWords)
        assertEquals("Use defaults from v1", wordsApi.words)
        assertTrue(wordsApi.values.isEmpty())
    }

    @Test
    fun optionalFreeTextParsesAndIsIgnoredWhenBlank() {
        val req = makeRequest(
            """
            [
              {"type":"choice","id":"db","options":[{"id":"1","label":"SQLite"},{"id":"2","label":"Postgres"}]},
              {"type":"free_text","id":"note","label":"Anything else you see (optional)","optional":true}
            ]
            """.trimIndent(),
        )
        val blocks = req.parsedBlocks()
        assertTrue((blocks[1] as DecisionBlock.FreeText).optional)
        val required = makeRequest("""[{"type":"free_text","id":"why"}]""")
        assertFalse((required.parsedBlocks()[0] as DecisionBlock.FreeText).optional)
        assertTrue(blockers(required, initialDraft(required)) == listOf("why"))
        assertTrue(
            blockers(required, initialDraft(required).copy(values = mapOf("why" to BlockValue.FreeText("   ")))) ==
                listOf("why"),
        )

        // The unpicked choice still blocks; the absent optional field does not.
        assertEquals(listOf("db"), blockers(req, initialDraft(req)))
        val picked = initialDraft(req).copy(values = mapOf("db" to BlockValue.Choice("2")))
        assertTrue(blockers(req, picked).isEmpty())
        assertEquals(LiveSummary("Postgres", ready = true), liveSummary(req, picked))
        val apiBlank = toApiAnswerDraft(req, picked)
        assertNull(apiBlank.words)
        assertFalse(apiBlank.values.containsKey("note"))
        assertEquals("2", apiBlank.values["db"]!!.jsonObject["option"]!!.jsonPrimitive.content)
        assertEquals("Postgres", apiBlank.values["db"]!!.jsonObject["label"]!!.jsonPrimitive.content)

        val blank = picked.copy(values = picked.values + mapOf("note" to BlockValue.FreeText("  \n\t ")))
        assertTrue(blockers(req, blank).isEmpty())
        assertEquals(LiveSummary("Postgres", ready = true), liveSummary(req, blank))
        val apiWhitespace = toApiAnswerDraft(req, blank)
        assertFalse(apiWhitespace.values.containsKey("note"))

        val written = picked.copy(values = picked.values + mapOf("note" to BlockValue.FreeText("  Anything else  ")))
        assertTrue(blockers(req, written).isEmpty())
        assertEquals(LiveSummary("Postgres · Anything else", ready = true), liveSummary(req, written))
        val apiWritten = toApiAnswerDraft(req, written)
        assertEquals("Anything else", apiWritten.values["note"]!!.jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun approvalAndDraftAttachOwnWordsAsNoteAndTrackDiff() {
        val req = makeRequest(
            """[{"type":"draft","id":"email","format":"email","text":"Add 10 seats on Monday."}]""",
        )
        val d = initialDraft(req).copy(
            values = mapOf("email" to BlockValue.Draft(approved = true, text = "Add 15 seats tomorrow.")),
            words = "Send after 9am",
        )
        val apiDraft = toApiAnswerDraft(req, d, approved = true)
        assertNull(apiDraft.words)
        val v = apiDraft.values["email"]!!.jsonObject
        assertEquals("draft", v["type"]!!.jsonPrimitive.content)
        assertEquals("true", v["approved"]!!.jsonPrimitive.content)
        assertEquals("true", v["changed"]!!.jsonPrimitive.content)
        assertEquals("Send after 9am", v["note"]!!.jsonPrimitive.content)
        assertEquals("Approved with 2 changes", summarizeDraft(req, d, approved = true))
        assertEquals("Rejected", summarizeDraft(req, d, approved = false))
    }

    @Test
    fun wordDiffGroupsRewrittenPhrasesAndCountsChanges() {
        assertEquals(0, changeCount("Hello world", "Hello world"))
        assertEquals(1, changeCount("add 10 seats", "add 15 seats"))
        assertEquals(2, changeCount("add 10 seats on Monday.", "add 15 seats tomorrow."))
        val diff = wordDiff("send on Monday.", "send tomorrow.")
        assertEquals(
            listOf(
                DiffPiece(DiffOp.Same, "send "),
                DiffPiece(DiffOp.Del, "on Monday."),
                DiffPiece(DiffOp.Add, "tomorrow."),
            ),
            diff,
        )
    }

    @Test
    fun mayReopenRespectsTenMinuteWindowOwnAnswerAndElsewhere() {
        val now = 20L * 60 * 1000
        val fresh = Answer(words = "ok", at = now - 5 * 60 * 1000, by = "ada")
        val expired = Answer(words = "ok", at = now - REOPEN_WINDOW_MS, by = "ada")
        val other = Answer(words = "ok", at = now - 1000, by = "bo")
        val elsewhere = Answer(words = "ok", via = Answer.VIA_ELSEWHERE, where = "chat", at = now - 1000, by = "ada")

        assertTrue(mayReopen(fresh, "ada", now))
        assertFalse(mayReopen(expired, "ada", now))
        assertFalse(mayReopen(other, "ada", now))
        assertFalse(mayReopen(elsewhere, "ada", now))
    }

    @Test
    fun formatsCurrencyPrefixAndOtherUnitsSuffix() {
        assertEquals("€120", formatValue(120.0, "€"))
        assertEquals("120 req/min", formatValue(120.0, "req/min"))
        assertEquals("1,500 s", formatValue(1500.0, "s"))
        assertEquals("0.5 s", formatValue(0.5, "s"))
        assertEquals("Google", appName(AppInfo("mail.google.com")))
        assertEquals("Gmail", appName(AppInfo("mail.google.com", "Gmail")))
    }

    @Test
    fun demoSandboxPolicyBlocksAllNetworkOutsideExactTicket() {
        val ticket = "http://10.0.2.2:7795/demo/abc123"
        assertTrue(DemoSandboxPolicy.isAllowedRequest(ticket, ticket, isForMainFrame = true))
        assertFalse(DemoSandboxPolicy.isAllowedRequest(ticket, ticket, isForMainFrame = false))
        assertFalse(DemoSandboxPolicy.isAllowedRequest("https://example.com/probe", ticket, isForMainFrame = false))
        assertFalse(DemoSandboxPolicy.isAllowedRequest("http://10.0.2.2:7795/api/me", ticket, isForMainFrame = false))
        assertFalse(DemoSandboxPolicy.isAllowedNavigation("https://example.com", ticket))
        assertTrue(DemoSandboxPolicy.isAllowedNavigation(ticket, ticket))
        assertTrue(DemoSandboxPolicy.isAllowedRequest("data:image/png;base64,abc", ticket, isForMainFrame = false))
    }
}
