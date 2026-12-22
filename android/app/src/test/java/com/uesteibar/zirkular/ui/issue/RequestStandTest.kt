package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestStandTest {
    private fun request(state: String, answer: Answer? = null, blocks: String = "[]") = AgentRequest(
        id = "r1",
        issueKey = "ZIR-1",
        from = "a1",
        to = "u1",
        title = "Ship it?",
        blocks = Json.parseToJsonElement(blocks) as JsonArray,
        state = state,
        answer = answer,
        createdAt = 1,
    )

    private fun answered(values: String? = null, words: String? = null, via: String? = null) = request(
        AgentRequest.ANSWERED,
        Answer(values = values?.let { Json.parseToJsonElement(it) as JsonObject }, words = words, via = via, at = 2, by = "u1"),
    )

    @Test
    fun `a request stands where its state and its answer put it`() {
        val yes = """{"ok":{"type":"approval","approved":true}}"""
        val no = """{"ok":{"type":"approval","approved":false}}"""
        val cases = listOf(
            request(AgentRequest.PENDING) to RequestStand.Waiting,
            request(AgentRequest.WITHDRAWN) to RequestStand.Withdrawn,
            request(AgentRequest.ANSWERED) to RequestStand.Withdrawn,
            answered(values = """{"pick":{"type":"choice","option":"1"}}""") to RequestStand.Answered,
            answered(values = yes) to RequestStand.Approved,
            answered(values = no) to RequestStand.Rejected,
            answered(values = """{"mail":{"type":"draft","approved":false}}""") to RequestStand.Rejected,
            answered(values = no, words = "Not like this") to RequestStand.Answered,
            answered(values = yes, via = Answer.VIA_ELSEWHERE) to RequestStand.AnsweredElsewhere,
        )
        cases.forEach { (r, stand) -> assertEquals("${r.state} ${r.answer}", stand, requestStand(r)) }
    }

    @Test
    fun `the recommendation is that of the first question with options`() {
        val asked = request(
            AgentRequest.PENDING,
            blocks = """[{"type":"text","text":"Why"},{"type":"free_text","id":"t"},
                {"type":"choice","id":"c","options":[{"id":"1","label":"Dial"},{"id":"2","label":"Toggle","recommended":true}]}]""",
        )
        assertEquals("Toggle", recommendedLabel(asked))
        assertNull(recommendedLabel(request(AgentRequest.PENDING, blocks = """[{"type":"approval","id":"ok"}]""")))
    }
}
