package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.Withdrawal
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

    private val names = ChangeNames(member = { "Member $it" }, epic = { null }, request = { null }, due = { it.day })

    private fun List<Part>.sentence() = joinToString("") { it.text }

    @Test
    fun `a card says who asks whom, and how many when they were asked together`() {
        val one = request(AgentRequest.PENDING)
        assertEquals("Member a1 asks Member u1", askParts(listOf(one), names).sentence())
        assertEquals("Member a1 asks Member u1 ·\u00A02\u00A0requests", askParts(listOf(one, one.copy(id = "r2")), names).sentence())
        val two = listOf(one, one.copy(id = "r2", from = "a2"), one.copy(id = "r3"))
        assertEquals("Member a1 and Member a2 ask Member u1 ·\u00A03\u00A0requests", askParts(two, names).sentence())
        val three = two + one.copy(id = "r4", from = "a3")
        assertEquals("Member a1, Member a2 and Member a3 ask Member u1 ·\u00A04\u00A0requests", askParts(three, names).sentence())
    }

    @Test
    fun `a card says who ended the request and how`() {
        fun ended(r: AgentRequest) = endParts(r, names).sentence()
        assertEquals("Member u1 answered", ended(answered(values = "{}")))
        assertEquals("Member u1 answered in their own words", ended(answered(words = "Later")))
        assertEquals(
            "Member a1 recorded Member u1’s answer",
            ended(request(AgentRequest.ANSWERED, Answer(via = Answer.VIA_ELSEWHERE, at = 2, by = "a1"))),
        )
        assertEquals("Member a1 withdrew the request", ended(request(AgentRequest.WITHDRAWN).copy(withdrawal = Withdrawal(at = 3, by = "a1"))))
        assertEquals("", ended(request(AgentRequest.PENDING)))
    }

    @Test
    fun `who ended a request comes with their avatar, as the one on the line is the asker's`() {
        val withdrawn = request(AgentRequest.WITHDRAWN).copy(withdrawal = Withdrawal(at = 3, by = "a1"))
        assertEquals(Part.Person("u1", "Member u1"), endParts(answered(values = "{}"), names).first())
        assertEquals(Part.Person("a1", "Member a1"), endParts(withdrawn, names).first())
    }

    @Test
    fun `requests asked together say how far along they are`() {
        val open = request(AgentRequest.PENDING)
        val done = answered(values = "{}")
        assertEquals("Waiting", bundleStand(listOf(open, open)))
        assertEquals("1 of 2 answered", bundleStand(listOf(open, done)))
        assertEquals("Answered", bundleStand(listOf(done, done)))
    }
}
