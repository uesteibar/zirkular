package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.MemberPatch
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MembersApiAndWritesTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "Ada", avatar = "AD", createdAt = 1)
    private val bot = Member(id = "a_bot", kind = "agent", name = "Bot", short = "Bot", avatar = "orbit", createdAt = 2)
    private val project = Project(id = "p_1", key = "ZIR", name = "Zirkular", nextNumber = 2, createdAt = 10)
    private lateinit var baseUrl: String
    private lateinit var creds: Credentials
    private lateinit var session: StoredSession

    @Before
    fun start() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        creds = Credentials(baseUrl, "zkd_tok")
        session = StoredSession(baseUrl, "zkd_tok", ada)
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String = "{}") =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun takeJson() = server.takeRequest().let { req ->
        val raw = req.body?.utf8().orEmpty()
        req to if (raw.isBlank()) null else Json.parseToJsonElement(raw).jsonObject
    }

    private fun makeStore(scope: kotlinx.coroutines.CoroutineScope, initial: Replica): ReplicaStore {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val backend = object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = initial.seq)
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        }
        val stream = object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                emit(StreamItem.Opened)
                for (item in events) emit(item)
            }
        }
        val cache = object : ReplicaCache {
            override suspend fun load(key: ReplicaKey): Replica? = initial
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        }
        return ReplicaStore(backend, stream, cache, scope)
    }

    @Test
    fun memberDeviceConnectAndInviteApiRoutesWork() = runTest {
        val memberJson = """{"member":{"id":"m_ada","kind":"human","name":"Ada","short":"Ada","avatar":"AD","avatar_image":null},"events":[]}"""
        reply(200, memberJson)
        reply(200, """{"devices":[{"id":"d_1","name":"Pixel 8","platform":"android","created_at":10,"last_used_at":20,"current":true}]}""")
        reply(204, "")
        reply(201, """{"code":"ABC-123","expires_at":9999,"url":"zirkular://pair?server=http%3A%2F%2Flocal&code=ABC-123"}""")
        reply(201, """{"code":"XYZ-789","expires_at":8888}""")
        reply(201, """{"url":"http://local/invite/tok","code":"tok","expires_at":7777}""")

        api.updateMember(creds, "m_ada", MemberPatch(avatarImage = SetTo(null)))
        val devs = api.devices(creds)
        api.revokeDevice(creds, "d_1")
        val pair = api.createPairingCode(creds)
        val connect = api.createConnectCode(creds)
        val invite = api.createInvite(creds)

        val (r1, b1) = takeJson()
        assertEquals("PATCH", r1.method)
        assertEquals("/api/members/m_ada", r1.target)
        assertTrue("avatar_image" in b1!!)
        assertEquals(JsonNull, b1["avatar_image"])



        val (r3, _) = takeJson()
        assertEquals("GET", r3.method)
        assertEquals("/api/devices", r3.target)
        assertEquals(1, devs.size)
        assertTrue(devs[0].current)

        val (r4, _) = takeJson()
        assertEquals("DELETE", r4.method)
        assertEquals("/api/devices/d_1", r4.target)

        val (r5, _) = takeJson()
        assertEquals("POST", r5.method)
        assertEquals("/api/devices/pairing-codes", r5.target)
        assertEquals("ABC-123", pair.code)

        val (r6, _) = takeJson()
        assertEquals("POST", r6.method)
        assertEquals("/api/connect-codes", r6.target)
        assertEquals("XYZ-789", connect.code)

        val (r7, _) = takeJson()
        assertEquals("POST", r7.method)
        assertEquals("/api/invites", r7.target)
        assertEquals("http://local/invite/tok", invite.url)
    }

    @Test
    fun setAvatarAndRemoveMemberApplyOptimisticOverlaysAndCommit() = runTest {
        val initial = Replica(
            seq = 10,
            members = mapOf(ada.id to ada, bot.id to bot),
            projects = mapOf(project.id to project),
        )
        val store = makeStore(backgroundScope, initial)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api)

        val dataUri = "data:image/png;base64,iVBORw0KGgo="
        reply(
            200,
            """{"member":{"id":"m_ada","kind":"human","name":"Ada","short":"Ada","avatar":"AD","avatar_image":"$dataUri"},"events":[{"seq":11,"at":100,"actor":"m_ada","kind":"member.updated","payload":{"id":"m_ada","avatar_image":{"to":"$dataUri"}}}]}""",
        )
        val res1 = writes.setMemberAvatar(ada.id, dataUri)
        assertTrue(res1 is WriteResult.Ok)
        assertEquals(dataUri, store.state.value.view.members[ada.id]?.avatarImage)

        reply(
            200,
            """{"member":{"id":"a_bot","kind":"agent","name":"Bot","short":"Bot","avatar":"orbit","revoked_at":200},"events":[{"seq":12,"at":200,"actor":"m_ada","kind":"workspace.member_removed","payload":{"member":"a_bot"}}]}""",
        )
        val res2 = writes.removeMember("home", bot.id)
        assertTrue(res2 is WriteResult.Ok)
        assertNotNull(store.state.value.view.members[bot.id]?.revokedAt)
    }

    @Test
    fun pickAllowedAgentOptimisticallyUpdatesAndUndoSendsInversePatch() = runTest {
        val issue = Issue(
            key = "ZIR-1", projectId = project.id, number = 1, title = "Task",
            status = IssueStatus.InProgress.wire, assigneeId = bot.id, rank = "a0",
            creatorId = ada.id, createdAt = 1, updatedAt = 1,
            claim = Claim(member = bot.id, session = "s1", expiresAt = 9999, renewedAt = 10),
        )
        val initial = Replica(
            seq = 10,
            members = mapOf(ada.id to ada, bot.id to bot),
            projects = mapOf(project.id to project),
            issues = mapOf(issue.key to issue),
            requests = mapOf(
                "r_1" to AgentRequest(id = "r_1", issueKey = issue.key, from = bot.id, to = ada.id, title = "Ship it?", state = AgentRequest.PENDING, createdAt = 1),
            ),
        )
        val store = makeStore(backgroundScope, initial)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api)

        reply(200, """{"events":[{"seq":11,"at":100,"actor":"m_ada","kind":"project.agent_access","payload":{"id":"p_1","access":"selected","agents":[]}}]}""")
        reply(200, """{"events":[{"seq":12,"at":101,"actor":"m_ada","kind":"project.agent_access","payload":{"id":"p_1","access":"all"}}]}""")

        val handle = writes.pickAllowedAgent(backgroundScope, project.id, bot.id)!!
        assertEquals("Bot can no longer use Zirkular. ZIR-1 unassigned, 1 question withdrawn", handle.message)
        assertTrue(handle.await() is WriteResult.Ok)

        // Optimistic view shows restricted project and unassigned/released issue.
        assertEquals(AgentAccess.SELECTED, store.state.value.view.projects[project.id]?.agentAccess)
        assertNull(store.state.value.view.issues["ZIR-1"]?.assigneeId)
        assertNull(store.state.value.view.issues["ZIR-1"]?.claim)
        assertEquals(AgentRequest.WITHDRAWN, store.state.value.view.requests["r_1"]?.state)

        val (r1, b1) = takeJson()
        assertEquals("PATCH", r1.method)
        assertEquals("/api/projects/p_1", r1.target)
        assertEquals(bot.id, b1!!["remove"]!!.jsonArray[0].jsonPrimitive.content)

        // Undo sends inverse patch (reopen to all).
        assertTrue(handle.undo() is WriteResult.Ok)
        assertEquals(AgentAccess.ALL, store.state.value.view.projects[project.id]?.agentAccess)
        val (r2, b2) = takeJson()
        assertEquals("PATCH", r2.method)
        assertEquals("/api/projects/p_1", r2.target)
        assertEquals(AgentAccess.ALL, b2!!["agent_access"]!!.jsonPrimitive.content)
    }
}
