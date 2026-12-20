package com.uesteibar.zirkular.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineScanTest {
    @Test
    fun `finds each inline form with its markers`() {
        val text = "a **b** @{m_1} `c` [d](https://x.test) ZIR-4"
        val spans = scanInline(text)
        assertEquals(
            listOf(SpanKind.Strong, SpanKind.Mention, SpanKind.Code, SpanKind.Link, SpanKind.Issue),
            spans.map { it.kind },
        )
        assertEquals("**b**", text.substring(spans[0].start, spans[0].end))
        assertEquals("@{m_1}", text.substring(spans[1].start, spans[1].end))
        val link = spans[3]
        assertEquals("[d](https://x.test)", text.substring(link.start, link.end))
        assertEquals("d", text.substring(link.start + link.open, link.end - link.close))
    }

    @Test
    fun `nested forms sit inside their parent`() {
        val text = "**a *b* @{m_1}**"
        val kinds = scanInline(text).map { it.kind }
        assertEquals(listOf(SpanKind.Strong, SpanKind.Em, SpanKind.Mention), kinds)
    }

    @Test
    fun `an unsafe link and a foreign picture are plain text`() {
        assertEquals(emptyList<InlineSpan>(), scanInline("[x](javascript:alert(1)) ![y](https://x.test/y.png)"))
    }

    @Test
    fun `a caret inside an atom is found, at its edges it is not`() {
        val spans = scanInline("hi @{m_1}")
        assertEquals(SpanKind.Mention, atomAround(spans, 5)?.kind)
        assertEquals(null, atomAround(spans, 3))
        assertEquals(null, atomAround(spans, 9))
    }
}
