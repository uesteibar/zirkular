package com.uesteibar.zirkular.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushPayloadTest {
    private val show = """
        {"v":1,"type":"show","issue":"ZIR-12","title":"Ship push","count":3,"alert":true,
         "newest":{"kind":"mention","actor":"Tenex","text":"Look, @Ada"},"open":{"issue":"ZIR-12"}}
    """.trimIndent()

    @Test
    fun `a show names the issue, the newest item and where a tap opens`() {
        val m = PushPayload.parse(show) as PushMessage.Show

        assertEquals("ZIR-12", m.issue)
        assertEquals("Ship push", m.title)
        assertEquals(3, m.count)
        assertEquals(true, m.alert)
        assertEquals(PushKind.Mention, m.newest.kind)
        assertEquals("Tenex", m.newest.actor)
        assertEquals("Look, @Ada", m.newest.text)
        assertEquals(PushOpen.Issue("ZIR-12"), m.open)
    }

    @Test
    fun `a show can open a request, and be silent`() {
        val m = PushPayload.parse(
            """{"v":1,"type":"show","issue":"ZIR-12","title":"T","count":1,"alert":false,
               "newest":{"kind":"request","actor":"Tenex","text":"Approve?"},"open":{"request":"r_9f2"}}""",
        ) as PushMessage.Show

        assertEquals(PushOpen.Request("r_9f2"), m.open)
        assertEquals(false, m.alert)
        assertEquals(PushKind.Request, m.newest.kind)
    }

    @Test
    fun `a clear names the issue`() {
        assertEquals(PushMessage.Clear("ZIR-12"), PushPayload.parse("""{"v":1,"type":"clear","issue":"ZIR-12"}"""))
    }

    @Test
    fun `a payload names its workspace when the server knows more than one`() {
        val inHome = show.replace("\"title\"", "\"workspace\":\"home\",\"title\"")

        assertEquals("home", (PushPayload.parse(inHome) as PushMessage.Show).workspace)
        assertNull((PushPayload.parse(show) as PushMessage.Show).workspace)
        assertEquals(
            PushMessage.Clear("ZIR-12", "home"),
            PushPayload.parse("""{"v":1,"type":"clear","issue":"ZIR-12","workspace":"home"}"""),
        )
    }

    @Test
    fun `an unknown version or type shows nothing`() {
        assertNull(PushPayload.parse(show.replace("\"v\":1", "\"v\":2")))
        assertNull(PushPayload.parse(show.replace("\"show\"", "\"badge\"")))
    }

    @Test
    fun `text that is not a payload shows nothing`() {
        assertNull(PushPayload.parse("not json"))
        assertNull(PushPayload.parse("""{"v":1,"type":"show","issue":"ZIR-12"}"""))
        assertNull(PushPayload.parse("""{"v":1,"type":"clear"}"""))
    }

    @Test
    fun `fields a later server adds are ignored`() {
        val m = PushPayload.parse(show.replace("\"count\":3", "\"count\":3,\"extra\":{\"a\":1}"))

        assertEquals(3, (m as PushMessage.Show).count)
    }

    @Test
    fun `who wrote is named by id, and a server from before that is still read`() {
        fun actorId(extra: String) = (PushPayload.parse(
            """{"v":1,"type":"show","issue":"ZIR-12","title":"t","count":1,"alert":true,
            "newest":{"kind":"mention","actor":"Bo","text":"x"$extra},"open":{"issue":"ZIR-12"}}""",
        ) as PushMessage.Show).newest.actorId

        assertEquals("m_bo", actorId(""","actor_id":"m_bo""""))
        assertNull(actorId(""))
        assertNull(actorId(""","actor_id":7"""))
    }
}
