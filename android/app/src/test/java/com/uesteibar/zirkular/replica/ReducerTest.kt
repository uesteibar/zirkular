package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/reducer.test.ts, with the same fixtures. */
class ReducerTest {
    private val events = Events()

    private fun ev(kind: String, payload: String = "{}", issueKey: String? = null, actor: String = "u1") =
        events.ev(kind, payload, issueKey, actor)

    private fun issueCreated(key: String = "ZIR-1", extra: String = "{}") = events.issueCreated(key, extra)

    private fun withIssue() = events.withIssue()

    // recurrences

    private fun recurrenceBase() = applyEvents(
        Replica.EMPTY,
        listOf(ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""), issueCreated("ZIR-1")),
    )

    @Test
    fun `keeps a new recurrence as defined, and the issue it was made from becomes its first copy`() {
        val r = applyEvent(recurrenceBase(), ev(Kind.RECURRENCE_CREATED, JsonObject(json(DEFINITION) + json("""{"from_issue":"ZIR-1"}""")).toString()))
        assertEquals(definition(), r.recurrences["rec1"])
        assertEquals("rec1", r.issue().recurrenceId)
    }

    @Test
    fun `changes the rule, a template field and the pause from recurrence updated, and stamps the time`() {
        var r = applyEvent(recurrenceBase(), ev(Kind.RECURRENCE_CREATED, DEFINITION))
        r = applyEvent(
            r,
            ev(
                Kind.RECURRENCE_UPDATED,
                """{"id":"rec1",
                "text":{"from":"every weekday at 9","to":"every monday"},
                "rule":{"from":"FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0","to":"FREQ=WEEKLY;BYDAY=MO"},
                "sentence":{"from":"Every weekday at 09:00","to":"Every Monday at 00:00"},
                "title":{"from":"Daily report","to":"Weekly report"},
                "assignee_id":{"from":"u1","to":null},
                "labels":{"from":[],"to":["ops"]},
                "paused":{"from":false,"to":true}}""",
            ),
        )
        val rec = r.recurrences.getValue("rec1")
        assertEquals("every monday", rec.text)
        assertEquals("FREQ=WEEKLY;BYDAY=MO", rec.rule)
        assertEquals("Every Monday at 00:00", rec.sentence)
        assertEquals("Europe/Madrid", rec.tz)
        assertTrue(rec.paused)
        assertEquals(RecurrenceTemplate(title = "Weekly report", description = "", labels = listOf("ops"), assigneeId = null), rec.template)
        assertTrue(rec.updatedAt > 900)
    }

    @Test
    fun `a deleted recurrence goes, and comes back as it was`() {
        var r = applyEvent(recurrenceBase(), ev(Kind.RECURRENCE_CREATED, DEFINITION))
        r = applyEvent(r, ev(Kind.RECURRENCE_DELETED, DEFINITION))
        assertEquals(emptyMap<String, Recurrence>(), r.recurrences)
        r = applyEvent(r, ev(Kind.RECURRENCE_RESTORED, DEFINITION))
        assertEquals(definition(), r.recurrences["rec1"])
    }

    @Test
    fun `a copy carries its recurrence and the period it stands for`() {
        val r = applyEvent(recurrenceBase(), issueCreated("ZIR-2", """{"number":2,"recurrence_id":"rec1","occurrence_at":1797926400000}"""))
        assertEquals("rec1", r.issue("ZIR-2").recurrenceId)
        assertEquals(1_797_926_400_000L, r.issue("ZIR-2").occurrenceAt)
        assertNull(r.issue().recurrenceId)
    }

    @Test
    fun `a snapshot brings the recurrences without what the server computes when it reads`() {
        val read = JsonObject(json(DEFINITION) + json("""{"open_copy":null,"next_at":1,"queued":0,"ended":false}"""))
        val snap = ZkJson.decodeFromString(Snapshot.serializer(), """{"seq":5,"recurrences":[$read]}""")
        assertEquals(mapOf("rec1" to definition()), fromSnapshot(snap).recurrences)
    }

    @Test
    fun `knows the four recurrence kinds`() {
        listOf("recurrence.created", "recurrence.updated", "recurrence.deleted", "recurrence.restored").forEach {
            assertTrue(it, isKnownKind(it))
        }
    }

    private fun definition() = Recurrence(
        id = "rec1",
        projectId = "p1",
        text = "every weekday at 9",
        rule = "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0",
        ruleKind = "rrule",
        sentence = "Every weekday at 09:00",
        tz = "Europe/Madrid",
        startsAt = 900,
        template = RecurrenceTemplate(title = "Daily report", assigneeId = "u1"),
        paused = false,
        makerId = "u1",
        createdAt = 900,
        updatedAt = 900,
    )

    // epics

    private fun epicBase() = applyEvents(
        Replica.EMPTY,
        listOf(
            ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
            ev("epic.created", """{"id":"e1","project_id":"p1","name":"Sync","description":"Offline first"}"""),
            issueCreated("ZIR-1"),
        ),
    )

    @Test
    fun `keeps the description an epic is created with, and changes it`() {
        var r = epicBase()
        assertEquals("Offline first", r.epics.getValue("e1").description)
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","description":{"from":"Offline first","to":"Sync everywhere"}}"""))
        assertEquals("Sync", r.epics.getValue("e1").name)
        assertEquals("Sync everywhere", r.epics.getValue("e1").description)
    }

    @Test
    fun `archives and unarchives an epic from epic updated, and an epic starts unarchived`() {
        var r = epicBase()
        assertFalse(r.epics.getValue("e1").archived)
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","archived":true}"""))
        assertEquals("Sync", r.epics.getValue("e1").name)
        assertTrue(r.epics.getValue("e1").archived)
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","name":{"from":"Sync","to":"Sync 2"}}"""))
        assertTrue(r.epics.getValue("e1").archived)
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","archived":false}"""))
        assertFalse(r.epics.getValue("e1").archived)
    }

    @Test
    fun `archiving leaves the issues in the epic`() {
        var r = applyEvent(epicBase(), ev("issue.updated", """{"epic":{"from":null,"to":"e1"}}""", "ZIR-1"))
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","archived":true}"""))
        assertEquals("e1", r.issue().epicId)
    }

    @Test
    fun `a restored epic comes back archived as it was`() {
        var r = applyEvent(epicBase(), ev("epic.updated", """{"id":"e1","archived":true}"""))
        r = applyEvent(r, ev("epic.deleted", """{"id":"e1","project_id":"p1","name":"Sync","issues":0}"""))
        r = applyEvent(r, ev("epic.restored", """{"id":"e1","project_id":"p1","name":"Sync","description":"","created_at":1,"archived":true}"""))
        assertTrue(r.epics.getValue("e1").archived)
    }

    @Test
    fun `an epic created without a description has an empty one`() {
        val r = applyEvent(epicBase(), ev("epic.created", """{"id":"e2","project_id":"p1","name":"Plain"}"""))
        assertEquals("", r.epics.getValue("e2").description)
    }

    @Test
    fun `a deleted epic goes away and its issues stay, without an epic`() {
        var r = applyEvent(epicBase(), ev("issue.updated", """{"epic":{"from":null,"to":"e1"}}""", "ZIR-1"))
        r = applyEvents(
            r,
            listOf(
                ev("issue.updated", """{"epic":{"from":"e1","to":null}}""", "ZIR-1"),
                ev("epic.deleted", """{"id":"e1","project_id":"p1","name":"Sync","issues":1}"""),
            ),
        )
        assertEquals(emptyMap<String, Epic>(), r.epics)
        assertNull(r.issue().epicId)
    }

    // personal projects

    private fun personal() = applyEvents(
        Replica.EMPTY,
        listOf(
            ev("project.created", """{"id":"pp","key":"ANA","name":"Ana","owner_id":"u1"}"""),
            ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
        ),
    )

    @Test
    fun `knows who owns a project, and that a shared one has no owner`() {
        val r = personal()
        assertEquals("u1", r.projects.getValue("pp").ownerId)
        assertNull(r.projects.getValue("p1").ownerId)
    }

    @Test
    fun `lets agents in and takes them out, each once, in the order they came`() {
        var r = personal()
        r = applyEvent(r, ev("project.agent_invited", """{"id":"pp","member":"a1"}"""))
        r = applyEvent(r, ev("project.agent_invited", """{"id":"pp","member":"a2"}"""))
        r = applyEvent(r, ev("project.agent_invited", """{"id":"pp","member":"a1"}"""))
        assertEquals(listOf("a1", "a2"), r.projects.getValue("pp").agents)
        r = applyEvent(r, ev("project.agent_removed", """{"id":"pp","member":"a1"}"""))
        assertEquals(listOf("a2"), r.projects.getValue("pp").agents)
    }

    @Test
    fun `ignores an invitation to a project the replica does not hold`() {
        val r = applyEvent(Replica.EMPTY, ev("project.agent_invited", """{"id":"gone","member":"a1"}"""))
        assertEquals(emptyMap<String, Project>(), r.projects)
    }

    @Test
    fun `reads owner and agents from a snapshot`() {
        val r = fromSnapshot(snapshot("""{"seq":4,"projects":[{"id":"pp","key":"ANA","name":"Ana","next_number":1,"created_at":1,"owner_id":"u1","agents":["a1"]}]}"""))
        assertEquals("u1", r.projects.getValue("pp").ownerId)
        assertEquals(listOf("a1"), r.projects.getValue("pp").agents)
    }

    // project.deleted

    @Test
    fun `removes the project with its epics, issues, requests and history, and leaves other projects`() {
        var r = applyEvents(
            Replica.EMPTY,
            listOf(
                ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
                ev("project.created", """{"id":"p2","key":"OTH","name":"Other"}"""),
                ev("epic.created", """{"id":"e1","project_id":"p1","name":"Epic"}"""),
                issueCreated("ZIR-1"),
                issueCreated("OTH-1", """{"project_id":"p2"}"""),
                ev("request.created", APPROVAL_REQUEST, "ZIR-1"),
            ),
        )
        r = applyEvent(r, ev("project.deleted", """{"id":"p1","key":"ZIR","name":"Zirkular","issues":1}"""))
        assertEquals(setOf("p2"), r.projects.keys)
        assertEquals(emptyMap<String, Epic>(), r.epics)
        assertEquals(setOf("OTH-1"), r.issues.keys)
        assertEquals(emptyMap<String, AgentRequest>(), r.requests)
        assertEquals(setOf("OTH-1"), r.history.keys)
    }

    // issue.deleted

    @Test
    fun `removes the issue, its requests and its history, and leaves the others`() {
        fun request(id: String, key: String) =
            ev("request.created", """{"id":"$id","to":"u2","title":"OK?","blocks":[{"type":"approval","id":"approval"}]}""", key)
        val comment = ev("comment.created", """{"id":"c1","body":"hi","mentions":[]}""", "ZIR-1")
        var r = applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1"), issueCreated("ZIR-2"), comment, request("r1", "ZIR-1"), request("r2", "ZIR-2")))
        r = applyEvent(r, ev("issue.deleted", """{"key":"ZIR-1","title":"First","project_id":"p1"}""", "ZIR-1"))
        assertEquals(setOf("ZIR-2"), r.issues.keys)
        assertEquals(setOf("r2"), r.requests.keys)
        assertNull(r.history["ZIR-1"])
        assertEquals(2, r.history.getValue("ZIR-2").size)
    }

    @Test
    fun `does not fail on an issue the replica never held`() {
        val r = withIssue()
        assertEquals(r.issues, applyEvent(r, ev("issue.deleted", """{"key":"ZIR-9"}""", "ZIR-9")).issues)
    }

    // restores

    private val restoredProject = Project(id = "p1", key = "ZIR", name = "Zirkular", nextNumber = 3, createdAt = 900)

    private fun restoredIssue(key: String): Issue =
        applyEvents(Replica.EMPTY, listOf(issueCreated(key))).issue(key).copy(updatedAt = 1_010)

    private fun Issue.atThree() =
        copy(dueDate = "2027-01-15", dueTime = "15:00", dueTz = "America/New_York", dueAt = 1_800_043_200_000)

    private val whyRequest = ZkJson.decodeFromString(
        AgentRequest.serializer(),
        """{"id":"r1","issue_key":"ZIR-1","from":"a1","to":"u1","title":"Why?","blocks":[{"type":"free_text","id":"free_text"}],"state":"pending","answer":null,"withdrawal":null,"created_at":1005}""",
    )

    /** What a delete took, as the server sends it back: each row keeps the `seq` it was written at. */
    private fun slice(key: String, issue: Issue = restoredIssue(key)): JsonObject = buildJsonObject {
        put("issue", ZkJson.encodeToJsonElement(Issue.serializer(), issue))
        put("comments", rows("""{"seq":6,"id":"c1","issue_key":"$key","author_id":"u1","body":"hi","mentions":[],"at":1006}"""))
        put("requests", JsonArray(listOf(kept(ZkJson.encodeToJsonElement(AgentRequest.serializer(), whyRequest.copy(issueKey = key)) as JsonObject, 7))))
        put("links", rows("""{"seq":8,"kind":"blocks","from":"$key","to":"ZIR-9"}"""))
        put("mentions", rows("""{"seq":9,"from":"$key","to":"ZIR-9","comment_id":null,"actor":"u1","at":1004}"""))
    }

    private fun kept(row: JsonObject, seq: Long) = JsonObject(row + ("seq" to JsonPrimitive(seq)))

    private fun rows(vararg row: String) = JsonArray(row.map(::json))

    /** A move's new issue: what a restore carries, plus the old keys it came from. */
    private fun moved(key: String, issue: Issue, from: String): JsonObject =
        JsonObject(slice(key, issue) + ("from" to JsonPrimitive(from)) + ("root" to JsonPrimitive(from)))

    @Test
    fun `a moved issue arrives under its new key, takes the number and says where it came from`() {
        val before = Replica.EMPTY.copy(projects = mapOf("p1" to restoredProject))
        val new = restoredIssue("ZIR-7").copy(number = 7).atThree()
        val r = applyEvent(before, ev("issue.moved", moved("ZIR-7", new, "WEB-2").toString(), "ZIR-7"))
        assertTrue(isKnownKind("issue.moved"))
        assertEquals(new, r.issue("ZIR-7"))
        assertEquals(whyRequest.copy(issueKey = "ZIR-7"), r.requests["r1"])
        assertEquals(listOf("c1"), r.comments.getValue("ZIR-7").map { it.id })
        assertEquals(8L, r.projects.getValue("p1").nextNumber)
        assertEquals(listOf("issue.moved"), r.history.getValue("ZIR-7").map { it.kind })
    }

    @Test
    fun `an issue comes back with its requests, links and mentions, as it was`() {
        val was = restoredIssue("ZIR-2").atThree()
        val r = applyEvent(withIssue(), ev("issue.restored", slice("ZIR-2", was).toString(), "ZIR-2"))
        assertEquals(was, r.issue("ZIR-2"))
        assertEquals(whyRequest.copy(issueKey = "ZIR-2"), r.requests["r1"])
        assertEquals(listOf(IssueLink("blocks", "ZIR-2", "ZIR-9")), r.links)
        assertEquals(listOf(Mention(from = "ZIR-2", to = "ZIR-9", commentId = null, actor = "u1", at = 1_004)), r.mentions)
    }

    @Test
    fun `an epic comes back as it was`() {
        val epic = Epic(id = "e1", projectId = "p1", name = "Board", description = "Columns", createdAt = 950, archived = false)
        val restored = ev("epic.restored", """{"id":"e1","project_id":"p1","name":"Board","description":"Columns","created_at":950,"archived":false}""")
        assertEquals(mapOf("e1" to epic), applyEvent(Replica.EMPTY, restored).epics)
    }

    @Test
    fun `a project comes back with its epics and issues`() {
        val payload = buildJsonObject {
            put("id", "p1")
            put("project", ZkJson.encodeToJsonElement(Project.serializer(), restoredProject))
            put("epics", rows("""{"id":"e1","project_id":"p1","name":"Board","description":"","created_at":950}"""))
            put("issues", JsonArray(listOf(slice("ZIR-1"), slice("ZIR-2"))))
        }
        val r = applyEvent(Replica.EMPTY, ev("project.restored", payload.toString()))
        assertEquals(mapOf("p1" to restoredProject), r.projects)
        assertEquals(mapOf("e1" to Epic(id = "e1", projectId = "p1", name = "Board", createdAt = 950)), r.epics)
        assertEquals(listOf("ZIR-1", "ZIR-2"), r.issues.keys.toList())
        assertEquals(2, r.links.size)
    }

    @Test
    fun `a reopened request is pending again with no answer`() {
        var r = applyEvents(
            withIssue(),
            listOf(
                ev("request.created", """{"id":"r1","to":"u1","title":"Why?","blocks":[{"type":"free_text","id":"free_text"}]}""", "ZIR-1", actor = "a1"),
                ev("request.answered", """{"id":"r1","words":"Because"}""", "ZIR-1"),
            ),
        )
        r = applyEvent(r, ev("request.reopened", """{"id":"r1"}""", "ZIR-1"))
        assertEquals(AgentRequest.PENDING, r.requests.getValue("r1").state)
        assertNull(r.requests.getValue("r1").answer)
    }

    @Test
    fun `someone who leaves the workspace is gone from it, and back when they are let in again`() {
        val joined = applyEvents(Replica.EMPTY, listOf(forgeJoined()))
        val id = joined.members.keys.single()

        val left = applyEvent(joined, ev("workspace.member_removed", """{"id":"w_1","member":"$id"}"""))
        assertNotNull(left.members.getValue(id).revokedAt)

        val back = applyEvent(left, ev("workspace.member_added", """{"id":"w_1","member":"$id","role":"member"}"""))
        assertNull(back.members.getValue(id).revokedAt)
    }

    @Test
    fun `a project taken to another workspace leaves with its issues`() {
        val here = applyEvents(Replica.EMPTY, listOf(ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""), issueCreated()))
        assertEquals(setOf("ZIR-1"), here.issues.keys)

        val after = applyEvent(here, ev("project.transferred", """{"id":"p1","from":"w_1","to":"w_2"}"""))

        assertEquals(emptyMap<String, Project>(), after.projects)
        assertEquals(emptyMap<String, Issue>(), after.issues)
    }

    @Test
    fun `labels are those the snapshot places in a workspace, or the plain list of a server without workspaces`() {
        val placed = Snapshot(seq = 1, labels = listOf("bug", "ops"), workspaceLabels = listOf(WorkspaceLabel("bug", "home")))

        assertEquals(listOf("bug"), fromSnapshot(placed).labels)
        assertEquals(listOf("bug", "ops"), fromSnapshot(placed.copy(workspaceLabels = null)).labels)
    }

    @Test
    fun `restores are kinds this build knows`() {
        for (kind in listOf("issue.restored", "epic.restored", "project.restored", "request.reopened")) assertTrue(kind, isKnownKind(kind))
    }

    // applyEvent

    private fun forgeJoined(extra: String = "{}") = ev(
        "member.joined",
        JsonObject(json("""{"id":"a1","kind":"agent","name":"Forge","short":"Forge","avatar":"stack","email":null,"role":null}""") + json(extra)).toString(),
    )

    @Test
    fun `adds a member with the join time as created_at`() {
        val e = forgeJoined()
        val r = applyEvent(Replica.EMPTY, e)
        assertEquals(Member(id = "a1", kind = "agent", name = "Forge", short = "Forge", avatar = "stack", createdAt = e.at, revokedAt = null), r.members["a1"])
    }

    @Test
    fun `knows who connected an agent, from its joining or from a later write`() {
        var r = applyEvent(Replica.EMPTY, forgeJoined("""{"connected_by":"u1"}"""))
        r = applyEvent(r, forgeJoined("""{"id":"a2","name":"Scout"}"""))
        assertEquals("u1", r.members.getValue("a1").connectedBy)
        assertNull(r.members.getValue("a2").connectedBy)
        r = applyEvent(r, ev("member.updated", """{"id":"a2","connected_by":{"from":"","to":"u1"}}""", actor = "system"))
        val later = r.members.getValue("a2")
        assertEquals(listOf("u1", "Scout"), listOf(later.connectedBy, later.name))
    }

    @Test
    fun `renames a member and keeps the rest`() {
        var r = applyEvent(Replica.EMPTY, forgeJoined())
        r = applyEvent(r, ev("member.updated", """{"id":"a1","name":{"from":"Forge","to":"Forge 2"},"short":{"from":"Forge","to":"F2"}}"""))
        val m = r.members.getValue("a1")
        assertEquals(listOf("Forge 2", "F2", "stack"), listOf(m.name, m.short, m.avatar))
    }

    @Test
    fun `keeps the image an agent joined with, replaces it, and clears it`() {
        val png = "data:image/png;base64,iVBORw0KGgo="
        val webp = "data:image/webp;base64,UklGRg=="
        var r = applyEvent(Replica.EMPTY, forgeJoined("""{"avatar_image":"$png"}"""))
        assertEquals(png, r.members.getValue("a1").avatarImage)
        r = applyEvent(r, ev("member.updated", """{"id":"a1","avatar_image":{"to":"$webp"}}"""))
        assertEquals(webp, r.members.getValue("a1").avatarImage)
        assertEquals("Forge", r.members.getValue("a1").name)
        r = applyEvent(r, ev("member.updated", """{"id":"a1","avatar_image":{"to":""}}"""))
        assertNull(r.members.getValue("a1").avatarImage)
    }

    @Test
    fun `reduces a member who joined before images existed`() {
        var r = applyEvent(Replica.EMPTY, forgeJoined())
        assertNull(r.members.getValue("a1").avatarImage)
        r = applyEvent(r, ev("member.updated", """{"id":"a1","name":{"from":"Forge","to":"F"}}"""))
        assertNull(r.members.getValue("a1").avatarImage)
        assertEquals("F", r.members.getValue("a1").name)
    }

    @Test
    fun `marks a member revoked at the event time`() {
        var r = applyEvent(Replica.EMPTY, forgeJoined())
        val e = ev("member.revoked", """{"id":"a1"}""")
        r = applyEvent(r, e)
        assertEquals(e.at, r.members.getValue("a1").revokedAt)
    }

    @Test
    fun `creates projects, epics and labels, and renames them`() {
        var r = applyEvent(Replica.EMPTY, ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""))
        r = applyEvent(r, ev("epic.created", """{"id":"e1","project_id":"p1","name":"Sync"}"""))
        r = applyEvent(r, ev("label.created", """{"name":"bug"}"""))
        r = applyEvent(r, ev("epic.updated", """{"id":"e1","name":{"from":"Sync","to":"Change log"}}"""))
        r = applyEvent(r, ev("project.updated", """{"id":"p1","name":{"from":"Zirkular","to":"Zirkular 2"}}"""))
        val p = r.projects.getValue("p1")
        assertEquals(listOf("ZIR", "Zirkular 2", 1L), listOf(p.key, p.name, p.nextNumber))
        assertEquals("Change log", r.epics.getValue("e1").name)
        assertEquals(listOf("bug"), r.labels)
    }

    @Test
    fun `takes the new key of a personal project that gave its own up, and keeps its name`() {
        var r = applyEvent(Replica.EMPTY, ev("project.created", """{"id":"p1","key":"ACME","name":"Acme","owner_id":"a1"}"""))
        r = applyEvent(r, ev("project.updated", """{"id":"p1","key":{"from":"ACME","to":"ACME2"}}"""))
        val p = r.projects.getValue("p1")
        assertEquals(listOf("ACME2", "Acme", "a1"), listOf(p.key, p.name, p.ownerId))
    }

    @Test
    fun `sets, changes and clears a project icon without touching its name`() {
        var r = applyEvent(Replica.EMPTY, ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""))
        r = applyEvent(r, ev("project.updated", """{"id":"p1","icon":{"from":"","to":"rocket"}}"""))
        assertEquals("Zirkular" to "rocket", r.projects.getValue("p1").let { it.name to it.icon })
        r = applyEvent(r, ev("project.updated", """{"id":"p1","icon":{"from":"rocket","to":"house"}}"""))
        assertEquals("house", r.projects.getValue("p1").icon)
        r = applyEvent(r, ev("project.updated", """{"id":"p1","name":{"from":"Zirkular","to":"Z"}}"""))
        assertEquals("Z" to "house", r.projects.getValue("p1").let { it.name to it.icon })
        r = applyEvent(r, ev("project.updated", """{"id":"p1","icon":{"from":"house","to":""}}"""))
        assertNull(r.projects.getValue("p1").icon)
    }

    @Test
    fun `creates an issue with the actor as creator and bumps the project counter`() {
        var r = applyEvent(Replica.EMPTY, ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""))
        val e = issueCreated("ZIR-1", """{"number":1}""")
        r = applyEvent(r, e)
        val i = r.issue()
        assertEquals(listOf("ZIR-1", "u1", e.at, e.at, "V", null), listOf(i.key, i.creatorId, i.createdAt, i.updatedAt, i.rank, i.pausedBy))
        assertEquals(2, r.projects.getValue("p1").nextNumber)
        assertEquals(listOf(e), r.history["ZIR-1"])
    }

    @Test
    fun `applies only the changed fields of issue updated and moves updated_at`() {
        val base = withIssue()
        val e = ev("issue.updated", """{"status":{"from":"todo","to":"done"},"assignee":{"from":null,"to":"a1"},"labels":{"from":[],"to":["bug"]}}""", "ZIR-1")
        val i = applyEvent(base, e).issue()
        assertEquals(listOf("First", "done", "a1", listOf("bug"), e.at), listOf(i.title, i.status, i.assigneeId, i.labels, i.updatedAt))
    }

    @Test
    fun `sets the pull requests of an issue from issue updated, and a new issue has none`() {
        val urls = listOf("https://github.com/o/r/pull/1", "https://github.com/o/r/pull/2")
        assertEquals(emptyList<String>(), withIssue().issue().pullRequests)
        var r = applyEvent(withIssue(), ev("issue.updated", """{"pull_requests":{"from":[],"to":["${urls[0]}","${urls[1]}"]}}""", "ZIR-1"))
        assertEquals(urls, r.issue().pullRequests)
        r = applyEvent(r, ev("issue.updated", """{"pull_requests":{"from":[],"to":["${urls[1]}"]}}""", "ZIR-1"))
        assertEquals(listOf(urls[1]), r.issue().pullRequests)
    }

    @Test
    fun `sets and clears the epic`() {
        var r = applyEvent(withIssue(), ev("issue.updated", """{"epic":{"from":null,"to":"e1"}}""", "ZIR-1"))
        assertEquals("e1", r.issue().epicId)
        r = applyEvent(r, ev("issue.updated", """{"epic":{"from":"e1","to":null}}""", "ZIR-1"))
        assertNull(r.issue().epicId)
    }

    @Test
    fun `sets, changes and clears the due date, and an issue created before due dates has none`() {
        assertNull(withIssue().issue().dueDate)
        assertEquals("2026-12-20", applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1", """{"due_date":"2026-12-20"}"""))).issue().dueDate)
        var r = applyEvent(withIssue(), ev("issue.updated", """{"due_date":{"from":null,"to":"2026-12-20"}}""", "ZIR-1"))
        assertEquals("2026-12-20", r.issue().dueDate)
        r = applyEvent(r, ev("issue.updated", """{"due_date":{"from":"2026-12-20","to":"2027-01-02"}}""", "ZIR-1"))
        assertEquals("2027-01-02", r.issue().dueDate)
        r = applyEvent(r, ev("issue.updated", """{"due_date":{"from":"2027-01-02","to":null}}""", "ZIR-1"))
        assertNull(r.issue().dueDate)
    }

    @Test
    fun `sets, changes and clears the complexity, and an issue created before complexity has none`() {
        assertNull(withIssue().issue().complexity)
        assertEquals("deep", applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1", """{"complexity":"deep"}"""))).issue().complexity)
        var r = applyEvent(withIssue(), ev("issue.updated", """{"complexity":{"from":null,"to":"mid"}}""", "ZIR-1"))
        assertEquals("mid", r.issue().complexity)
        r = applyEvent(r, ev("issue.updated", """{"complexity":{"from":"mid","to":"deep"}}""", "ZIR-1"))
        assertEquals("deep", r.issue().complexity)
        r = applyEvent(r, ev("issue.updated", """{"complexity":{"from":"deep","to":null}}""", "ZIR-1"))
        assertNull(r.issue().complexity)
    }

    @Test
    fun `issue ranked changes the rank only - not updated_at, not the history`() {
        val base = withIssue()
        val r = applyEvent(base, ev("issue.ranked", """{"rank":"a"}""", "ZIR-1"))
        assertEquals("a", r.issue().rank)
        assertEquals(base.issue().updatedAt, r.issue().updatedAt)
        assertEquals(base.history["ZIR-1"], r.history["ZIR-1"])
        assertTrue(r.seq > base.seq)
    }

    @Test
    fun `a comment moves updated_at and joins the history`() {
        val base = withIssue()
        val e = ev("comment.created", """{"id":"c1","body":"hi @{a1}","mentions":["a1"]}""", "ZIR-1")
        val r = applyEvent(base, e)
        assertEquals(e.at, r.issue().updatedAt)
        assertEquals(e, r.history.getValue("ZIR-1").last())
    }

    @Test
    fun `pause records who and when, resume clears it`() {
        val base = withIssue()
        val paused = ev("issue.paused", "{}", "ZIR-1", actor = "u2")
        var r = applyEvent(base, paused)
        assertEquals("u2" to paused.at, r.issue().let { it.pausedBy to it.pausedAt })
        r = applyEvent(r, ev("issue.resumed", "{}", "ZIR-1"))
        assertEquals(null to null, r.issue().let { it.pausedBy to it.pausedAt })
    }

    @Test
    fun `creates a pending request from the actor, with its blocks and app, and answers it with typed values`() {
        val base = withIssue()
        val blocks = """[{"type":"text","text":"Context"},$CHOICE]"""
        val created = ev("request.created", """{"id":"r1","to":"u1","title":"Pick","app":{"domain":"figma.com"},"blocks":$blocks}""", "ZIR-1", actor = "a1")
        var r = applyEvent(base, created)
        assertEquals(
            AgentRequest(
                id = "r1", issueKey = "ZIR-1", from = "a1", to = "u1", title = "Pick", app = json("""{"domain":"figma.com"}"""),
                blocks = ZkJson.parseToJsonElement(blocks) as JsonArray, state = AgentRequest.PENDING, answer = null, createdAt = created.at,
            ),
            r.requests["r1"],
        )
        val answered = ev("request.answered", """{"id":"r1","values":$CHOICE_VALUES}""", "ZIR-1", actor = "u1")
        r = applyEvent(r, answered)
        assertEquals(AgentRequest.ANSWERED, r.requests.getValue("r1").state)
        assertEquals(Answer(values = json(CHOICE_VALUES), by = "u1", at = answered.at), r.requests.getValue("r1").answer)
    }

    @Test
    fun `answers a request in own words instead of its controls`() {
        val base = withIssue()
        val asked = ev("request.created", """{"id":"r1","to":"u1","title":"Pick","blocks":[$CHOICE]}""", "ZIR-1", actor = "a1")
        val said = ev("request.answered", """{"id":"r1","words":"Neither"}""", "ZIR-1", actor = "u1")
        val r = applyEvents(base, listOf(asked, said))
        assertEquals(Answer(words = "Neither", by = "u1", at = said.at), r.requests.getValue("r1").answer)
    }

    @Test
    fun `records an answer the asker took from elsewhere, and a withdrawal`() {
        fun ask(id: String) = ev("request.created", """{"id":"$id","to":"u1","title":"Pick","blocks":[$CHOICE]}""", "ZIR-1", actor = "a1")
        var r = applyEvents(withIssue(), listOf(ask("r1"), ask("r2")))
        val elsewhere = ev(
            "request.resolved",
            """{"id":"r1","outcome":"answered_elsewhere","answer":{"values":$CHOICE_VALUES},"where":"Ada answered in chat"}""",
            "ZIR-1",
            actor = "a1",
        )
        r = applyEvent(r, elsewhere)
        assertEquals(AgentRequest.ANSWERED, r.requests.getValue("r1").state)
        assertEquals(
            Answer(values = json(CHOICE_VALUES), via = Answer.VIA_ELSEWHERE, where = "Ada answered in chat", by = "a1", at = elsewhere.at),
            r.requests.getValue("r1").answer,
        )
        val withdrawn = ev("request.resolved", """{"id":"r2","outcome":"withdrawn","reason":"Not needed"}""", "ZIR-1", actor = "a1")
        r = applyEvent(r, withdrawn)
        val r2 = r.requests.getValue("r2")
        assertEquals(AgentRequest.WITHDRAWN, r2.state)
        assertNull(r2.answer)
        assertEquals(Withdrawal(reason = "Not needed", by = "a1", at = withdrawn.at), r2.withdrawal)
    }

    @Test
    fun `ignores an event it has already seen, and keeps seq at the highest`() {
        val e = ev("label.created", """{"name":"x"}""")
        val once = applyEvent(Replica.EMPTY, e)
        assertSame(once, applyEvent(once, e))
        assertEquals(e.seq, once.seq)
    }

    @Test
    fun `applies local events (seq 0) without moving seq`() {
        val base = withIssue()
        val local = LogEvent(seq = LOCAL_SEQ, at = 5, actor = "u1", kind = "issue.updated", issueKey = "ZIR-1", payload = json("""{"title":{"from":"First","to":"Second"}}"""))
        val r = applyEvent(base, local)
        assertEquals("Second", r.issue().title)
        assertEquals(base.seq, r.seq)
    }

    @Test
    fun `leaves unknown kinds and events for unknown issues alone`() {
        val r = applyEvent(Replica.EMPTY, ev("issue.updated", """{"title":{"from":"a","to":"b"}}""", "NOPE-1"))
        assertEquals(emptyMap<String, Issue>(), r.issues)
        val unknown = ev("something.new")
        assertFalse(isKnownKind(unknown.kind))
        assertEquals(Replica.EMPTY.copy(seq = unknown.seq), applyEvent(Replica.EMPTY, unknown))
    }

    // mergeHistory

    @Test
    fun `merges loaded events with the ones that arrived live, once each, in order`() {
        val a = issueCreated()
        val b = ev("comment.created", """{"id":"c1","body":"x","mentions":[]}""", "ZIR-1")
        val c = ev("comment.created", """{"id":"c2","body":"y","mentions":[]}""", "ZIR-1")
        val live = applyEvents(Replica.EMPTY, listOf(a, c))
        val r = mergeHistory(live, "ZIR-1", listOf(a, b))
        assertEquals(listOf(a.seq, b.seq, c.seq), r.history.getValue("ZIR-1").map { it.seq })
    }

    @Test
    fun `takes the fetched event over the live one with the same seq - the server has folded the run it ends`() {
        val created = issueCreated()
        val live = ev("issue.updated", """{"description":{"from":"Hey","to":"Hey you"}}""", "ZIR-1")
        val folded = live.copy(payload = json("""{"description":{"from":"","to":"Hey you"}}"""))
        val r = mergeHistory(applyEvents(Replica.EMPTY, listOf(created, live)), "ZIR-1", listOf(created, folded))
        assertEquals(listOf(created, folded), r.history["ZIR-1"])
    }

    @Test
    fun `keeps local events last when history is merged`() {
        val created = issueCreated()
        val local = LogEvent(seq = LOCAL_SEQ, at = 5, actor = "u1", kind = "comment.created", issueKey = "ZIR-1", payload = json("""{"id":"local-1","body":"x","mentions":[]}"""))
        val later = ev("issue.paused", "{}", "ZIR-1")
        val r = mergeHistory(applyEvents(Replica.EMPTY, listOf(created, local)), "ZIR-1", listOf(created, later))
        assertEquals(listOf(created.seq, later.seq, LOCAL_SEQ), r.history.getValue("ZIR-1").map { it.seq })
    }

    // fromSnapshot

    @Test
    fun `indexes every collection and takes the seq`() {
        val snap = Snapshot(
            seq = 42,
            members = listOf(Member(id = "u1", kind = "human", name = "U", short = "U", avatar = "U", createdAt = 1)),
            projects = listOf(Project(id = "p1", key = "ZIR", name = "Z", nextNumber = 2, createdAt = 1)),
            epics = listOf(Epic(id = "e1", projectId = "p1", name = "E", createdAt = 1)),
            labels = listOf("bug"),
            issues = listOf(withIssue().issue()),
            requests = listOf(ZkJson.decodeFromString(AgentRequest.serializer(), """{"id":"r1","issue_key":"ZIR-1","from":"a1","to":"u1","title":"t","state":"pending","created_at":5}""")),
        )
        val r = fromSnapshot(snap)
        assertEquals(42, r.seq)
        assertEquals(setOf("ZIR-1"), r.issues.keys)
        assertEquals(JsonArray(emptyList()), r.requests.getValue("r1").blocks)
        assertNull(r.requests.getValue("r1").answer)
        assertEquals("U", r.members.getValue("u1").name)
        assertEquals(setOf("p1"), r.projects.keys)
        assertEquals(setOf("e1"), r.epics.keys)
        assertEquals(listOf("bug"), r.labels)
    }

    @Test
    fun `accepts a snapshot from a server that has no requests yet`() {
        assertEquals(emptyMap<String, AgentRequest>(), fromSnapshot(snapshot("""{"seq":1,"members":[],"projects":[],"epics":[],"labels":[],"issues":[]}""")).requests)
    }

    // claims

    private fun claimed(extra: String = "{}") = ev(
        "issue.claimed",
        JsonObject(json("""{"member":"a1","session":"s1","label":"PM chat","expires_at":5000000}""") + json(extra)).toString(),
        "ZIR-1",
        actor = "a1",
    )

    private fun released(reason: String = "released") = ev("issue.released", """{"member":"a1","reason":"$reason"}""", "ZIR-1")

    @Test
    fun `shows the claim with the event time as its last renewal, and leaves updated_at alone`() {
        val before = withIssue()
        val e = claimed()
        val r = applyEvent(before, e)
        assertEquals(Claim(member = "a1", session = "s1", label = "PM chat", url = null, expiresAt = 5_000_000, renewedAt = e.at), r.issue().claim)
        assertEquals(before.issue().updatedAt, r.issue().updatedAt)
        assertEquals(2, r.history.getValue("ZIR-1").size)
    }

    @Test
    fun `renews in place and shows the new expiry`() {
        var r = applyEvent(withIssue(), claimed())
        val e = claimed("""{"expires_at":9000000}""")
        r = applyEvent(r, e)
        assertEquals(9_000_000L to e.at, r.issue().claim?.let { it.expiresAt to it.renewedAt })
    }

    @Test
    fun `shows the url the event carries`() {
        val r = applyEvent(withIssue(), claimed("""{"url":"hermes://open/abc?profile=p"}"""))
        assertEquals("hermes://open/abc?profile=p", r.issue().claim?.url)
    }

    @Test
    fun `drops the claim on a release, whatever the reason`() {
        val before = withIssue()
        val r = applyEvents(before, listOf(claimed(), released("done")))
        assertNull(r.issue().claim)
        assertEquals(before.issue().updatedAt, r.issue().updatedAt)
    }

    @Test
    fun `drops the claim as soon as the issue moves to Done or Canceled, before the release arrives`() {
        for (to in listOf("done", "canceled")) {
            var r = applyEvent(withIssue(), claimed())
            r = applyEvent(r, ev("issue.updated", """{"status":{"from":"todo","to":"$to"}}""", "ZIR-1"))
            assertNull(to, r.issue().claim)
        }
        var r = applyEvent(withIssue(), claimed())
        r = applyEvent(r, ev("issue.updated", """{"status":{"from":"todo","to":"in_review"}}""", "ZIR-1"))
        assertNotNull(r.issue().claim)
    }

    @Test
    fun `takes the claim from a snapshot, without the server's stale flag`() {
        val issue = ZkJson.encodeToString(Issue.serializer(), withIssue().issue()).dropLast(1) +
            ""","claim":{"member":"a1","session":"s1","label":null,"url":null,"expires_at":5,"renewed_at":1,"stale":true}}"""
        val r = fromSnapshot(snapshot("""{"seq":3,"issues":[$issue]}"""))
        assertEquals(Claim(member = "a1", session = "s1", expiresAt = 5, renewedAt = 1), r.issue().claim)
    }

    // issue links

    private fun linkBase() = applyEvents(
        Replica.EMPTY,
        listOf(
            ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
            issueCreated("ZIR-1"),
            issueCreated("ZIR-2", """{"number":2}"""),
            issueCreated("ZIR-3", """{"number":3}"""),
        ),
    )

    private fun linked(kind: String, from: String, to: String) = ev("issue.linked", """{"kind":"$kind","from":"$from","to":"$to"}""", from)

    private fun unlinked(kind: String, from: String, to: String) = ev("issue.unlinked", """{"kind":"$kind","from":"$from","to":"$to"}""", from)

    @Test
    fun `a link is held once and goes when it is unlinked`() {
        var r = applyEvents(linkBase(), listOf(linked("blocks", "ZIR-1", "ZIR-2"), linked("blocks", "ZIR-1", "ZIR-2")))
        assertEquals(listOf(IssueLink("blocks", "ZIR-1", "ZIR-2")), r.links)
        r = applyEvent(r, unlinked("blocks", "ZIR-1", "ZIR-2"))
        assertEquals(emptyList<IssueLink>(), r.links)
    }

    @Test
    fun `a link joins the history of both issues, and the issue it was not written from has it once`() {
        val start = linkBase()
        val e = linked("parent", "ZIR-1", "ZIR-2")
        val r = applyEvent(start, e)
        assertEquals(e, r.history.getValue("ZIR-1").last())
        assertEquals(e, r.history.getValue("ZIR-2").last())
        assertFalse(r.history.getValue("ZIR-3").contains(e))
        assertEquals(1, mergeHistory(r, "ZIR-2", listOf(e)).history.getValue("ZIR-2").count { it.seq == e.seq })
    }

    @Test
    fun `a link does not count as an edit of the issue`() {
        val before = linkBase()
        assertEquals(before.issue("ZIR-1").updatedAt, applyEvent(before, linked("relates", "ZIR-1", "ZIR-2")).issue("ZIR-1").updatedAt)
    }

    @Test
    fun `deleting an issue takes its links and mentions, and deleting a project does too`() {
        var r = applyEvents(
            linkBase(),
            listOf(
                linked("blocks", "ZIR-1", "ZIR-2"),
                linked("parent", "ZIR-3", "ZIR-1"),
                ev("issue.updated", """{"description":{"from":"","to":"see ZIR-2"}}""", "ZIR-3"),
            ),
        )
        assertEquals(1, r.mentions.size)
        val deleted = applyEvent(r, ev("issue.deleted", """{"key":"ZIR-2"}""", "ZIR-2"))
        assertEquals(listOf(IssueLink("parent", "ZIR-3", "ZIR-1")), deleted.links)
        assertEquals(emptyList<Mention>(), deleted.mentions)
        r = applyEvent(r, ev("project.deleted", """{"id":"p1","key":"ZIR","name":"Zirkular","issues":3}"""))
        assertEquals(emptyList<IssueLink>(), r.links)
        assertEquals(emptyList<Mention>(), r.mentions)
    }

    @Test
    fun `the build knows both link kinds, so a cache can go past them`() {
        assertTrue(isKnownKind("issue.linked") && isKnownKind("issue.unlinked"))
    }

    // mentions

    private fun mentionBase() =
        applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1"), issueCreated("ZIR-2", """{"number":2}"""), issueCreated("ZIR-3", """{"number":3}""")))

    @Test
    fun `a description that names an issue is a mention of it, by whoever wrote it, then and no longer when the key goes`() {
        val base = mentionBase()
        val first = ev("issue.updated", """{"description":{"from":"","to":"Follows ZIR-1 and ZIR-3"}}""", "ZIR-2", actor = "u2")
        var r = applyEvent(base, first)
        assertEquals(
            listOf(Mention("ZIR-2", "ZIR-1", null, "u2", first.at), Mention("ZIR-2", "ZIR-3", null, "u2", first.at)),
            r.mentions,
        )
        r = applyEvent(r, ev("issue.updated", """{"description":{"from":"x","to":"Follows ZIR-1 only, and ZIR-2"}}""", "ZIR-2", actor = "u3"))
        assertEquals(listOf(Mention("ZIR-2", "ZIR-1", null, "u2", first.at)), r.mentions)
    }

    @Test
    fun `an issue created with a description, and a comment, are mentions too - a comment says which`() {
        var r = applyEvent(mentionBase(), ev("issue.created", """{"project_id":"p1","number":4,"title":"T","description":"about ZIR-1","status":"todo","rank":"a"}""", "ZIR-4"))
        r = applyEvent(r, ev("comment.created", """{"id":"c1","body":"also ZIR-1, not ZIR-3x","mentions":[]}""", "ZIR-2", actor = "u2"))
        assertEquals(
            listOf(Triple("ZIR-4", "ZIR-1", null), Triple("ZIR-2", "ZIR-1", "c1")),
            r.mentions.map { Triple(it.from, it.to, it.commentId) },
        )
    }

    @Test
    fun `an issue naming itself is not a mention`() {
        val r = applyEvent(mentionBase(), ev("comment.created", """{"id":"c1","body":"ZIR-1","mentions":[]}""", "ZIR-1"))
        assertEquals(emptyList<Mention>(), r.mentions)
    }

    @Test
    fun `a snapshot brings the links and mentions the server holds`() {
        val r = fromSnapshot(snapshot("""{"seq":5,"links":[{"kind":"relates","from":"A-1","to":"A-2"}],"mentions":[{"from":"A-1","to":"A-2","comment_id":null,"actor":"u1","at":3}]}"""))
        assertEquals(listOf(IssueLink("relates", "A-1", "A-2")), r.links)
        assertEquals(listOf(Mention("A-1", "A-2", null, "u1", 3)), r.mentions)
    }

    // agent access

    @Test
    fun `opens a new shared project to every agent and a personal one to none`() {
        val r = personal()
        assertEquals(AgentAccess.ALL, r.projects.getValue("p1").agentAccess)
        assertEquals(AgentAccess.SELECTED, r.projects.getValue("pp").agentAccess)
    }

    @Test
    fun `takes the mode and the list a project is given, and drops the list once it is open to all`() {
        var r = applyEvent(personal(), ev("project.agent_access", """{"id":"p1","key":"ZIR","access":"selected","agents":["a1","a2"]}"""))
        assertEquals(AgentAccess.SELECTED to listOf("a1", "a2"), r.projects.getValue("p1").let { it.agentAccess to it.agents })
        r = applyEvent(r, ev("project.agent_removed", """{"id":"p1","key":"ZIR","member":"a1"}"""))
        assertEquals(listOf("a2"), r.projects.getValue("p1").agents)
        r = applyEvents(
            r,
            listOf(
                ev("project.agent_invited", """{"id":"p1","key":"ZIR","member":"a1"}"""),
                ev("project.agent_access", """{"id":"p1","key":"ZIR","access":"all","agents":[]}"""),
            ),
        )
        assertEquals(AgentAccess.ALL, r.projects.getValue("p1").agentAccess)
        assertNull(r.projects.getValue("p1").agents)
    }

    @Test
    fun `knows the agent access kind, so a replica never skips it`() {
        assertTrue(isKnownKind("project.agent_access"))
    }

    @Test
    fun `reads the mode from a snapshot`() {
        val r = fromSnapshot(snapshot("""{"seq":4,"projects":[{"id":"p1","key":"ZIR","name":"Zirkular","next_number":1,"created_at":1,"agent_access":"selected","agents":["a1"]}]}"""))
        assertEquals(AgentAccess.SELECTED to listOf("a1"), r.projects.getValue("p1").let { it.agentAccess to it.agents })
    }

    // files on issues

    private fun file(id: String, key: String = "ZIR-1", commentId: String? = null) =
        IssueFile(id = id, issueKey = key, commentId = commentId, name = "$id.png", size = 70, type = "image/png", sha256 = "f".repeat(64), by = "u1", at = 1_500)

    private fun fileJson(file: IssueFile) = ZkJson.encodeToString(IssueFile.serializer(), file)

    private fun added(id: String, key: String = "ZIR-1", commentId: String? = null) = ev("file.added", fileJson(file(id, key, commentId)), key)

    @Test
    fun `shows a file once it is added, and lists the event in the issue history`() {
        val r = applyEvent(withIssue(), added("a_1"))
        assertEquals(file("a_1"), r.files["a_1"])
        assertEquals(listOf("issue.created", "file.added"), r.history.getValue("ZIR-1").map { it.kind })
    }

    @Test
    fun `takes a removed file away, and puts it back when it is restored`() {
        var r = applyEvents(withIssue(), listOf(added("a_1"), added("a_2")))
        r = applyEvent(r, ev("file.removed", fileJson(file("a_1")), "ZIR-1"))
        assertEquals(setOf("a_2"), r.files.keys)
        r = applyEvent(r, ev("file.restored", fileJson(file("a_1")), "ZIR-1"))
        assertEquals(setOf("a_1", "a_2"), r.files.keys)
        assertEquals(listOf("file.removed", "file.restored"), r.history.getValue("ZIR-1").map { it.kind }.takeLast(2))
    }

    @Test
    fun `a comment that names files takes them - they now belong to it`() {
        var r = applyEvents(withIssue(), listOf(added("a_1"), added("a_2")))
        r = applyEvent(r, ev("comment.created", """{"id":"c1","body":"here","mentions":[],"attachments":["a_1"]}""", "ZIR-1"))
        assertEquals("c1", r.files.getValue("a_1").commentId)
        assertNull(r.files.getValue("a_2").commentId)
    }

    @Test
    fun `a file restored after it left a comment is still on that comment`() {
        var r = applyEvents(withIssue(), listOf(added("a_1", "ZIR-1", "c1")))
        r = applyEvent(r, ev("file.removed", fileJson(file("a_1", "ZIR-1", "c1")), "ZIR-1"))
        r = applyEvent(r, ev("file.restored", fileJson(file("a_1", "ZIR-1", "c1")), "ZIR-1"))
        assertEquals("c1", r.files.getValue("a_1").commentId)
    }

    @Test
    fun `reads the files of a snapshot, and an old snapshot has none`() {
        assertEquals(setOf("a_1"), fromSnapshot(snapshot("""{"seq":3,"files":[${fileJson(file("a_1"))}]}""")).files.keys)
        assertEquals(emptyMap<String, IssueFile>(), fromSnapshot(snapshot("""{"seq":3}""")).files)
    }

    private fun filesSlice(issue: Issue, vararg files: IssueFile) = buildJsonObject {
        put("issue", ZkJson.encodeToJsonElement(Issue.serializer(), issue))
        put("requests", JsonArray(emptyList()))
        put("links", JsonArray(emptyList()))
        put("mentions", JsonArray(emptyList()))
        put("files", JsonArray(files.map { kept(json(fileJson(it)), 9) }))
    }

    @Test
    fun `a deleted issue takes its files, and its restore brings them back`() {
        var r = applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1"), issueCreated("ZIR-2"), added("a_1"), added("a_2", "ZIR-2")))
        val was = filesSlice(r.issue(), file("a_1"))
        r = applyEvent(r, ev("issue.deleted", """{"key":"ZIR-1","title":"First","project_id":"p1"}""", "ZIR-1"))
        assertEquals(setOf("a_2"), r.files.keys)
        r = applyEvent(r, ev("issue.restored", was.toString(), "ZIR-1"))
        assertEquals(file("a_1"), r.files["a_1"])
    }

    @Test
    fun `a deleted project takes the files of its issues, and its restore brings them back`() {
        var r = applyEvents(
            Replica.EMPTY,
            listOf(
                ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
                ev("project.created", """{"id":"p2","key":"OTH","name":"Other"}"""),
                issueCreated("ZIR-1"),
                issueCreated("OTH-1", """{"project_id":"p2"}"""),
                added("a_1"),
                added("a_2", "OTH-1"),
            ),
        )
        val payload = buildJsonObject {
            put("id", "p1")
            put("project", ZkJson.encodeToJsonElement(Project.serializer(), restoredProject))
            put("epics", JsonArray(emptyList()))
            put("issues", JsonArray(listOf(filesSlice(r.issue(), file("a_1")))))
        }
        r = applyEvent(r, ev("project.deleted", """{"id":"p1","key":"ZIR","name":"Zirkular","issues":1}"""))
        assertEquals(setOf("a_2"), r.files.keys)
        r = applyEvent(r, ev("project.restored", payload.toString()))
        assertEquals(setOf("a_1", "a_2"), r.files.keys)
    }

    @Test
    fun `files are kinds this build knows, so a cache is not dropped for them`() {
        for (kind in listOf("file.added", "file.removed", "file.restored")) assertTrue(kind, isKnownKind(kind))
    }

    // What the phone adds to the web's replica.

    @Test
    fun `a snapshot brings each issue's comments, oldest first`() {
        val r = fromSnapshot(
            snapshot(
                """{"seq":9,"comments":[
                {"id":"c2","issue_key":"ZIR-1","author_id":"u2","body":"second","mentions":[],"reply_to":"c1","reply_to_author":"u1","at":20},
                {"id":"c1","issue_key":"ZIR-1","author_id":"u1","body":"first","mentions":["a1"],"at":10},
                {"id":"c3","issue_key":"ZIR-2","author_id":"u1","body":"other","mentions":[],"at":15}]}""",
            ),
        )
        assertEquals(listOf("c1", "c2"), r.comments.getValue("ZIR-1").map { it.id })
        assertEquals(Comment(id = "c2", issueKey = "ZIR-1", authorId = "u2", body = "second", replyTo = "c1", replyToAuthor = "u1", at = 20), r.comments.getValue("ZIR-1").last())
        assertEquals(listOf("c3"), r.comments.getValue("ZIR-2").map { it.id })
    }

    @Test
    fun `a comment joins its issue's comments, written by the actor at the event time`() {
        val base = withIssue()
        val first = ev("comment.created", """{"id":"c1","body":"hi @{a1}","mentions":["a1"]}""", "ZIR-1", actor = "u2")
        val reply = ev("comment.created", """{"id":"c2","body":"yes","mentions":[],"reply_to":"c1","reply_to_author":"u2"}""", "ZIR-1")
        val r = applyEvents(base, listOf(first, reply))
        assertEquals(
            listOf(
                Comment(id = "c1", issueKey = "ZIR-1", authorId = "u2", body = "hi @{a1}", mentions = listOf("a1"), at = first.at),
                Comment(id = "c2", issueKey = "ZIR-1", authorId = "u1", body = "yes", replyTo = "c1", replyToAuthor = "u2", at = reply.at),
            ),
            r.comments["ZIR-1"],
        )
    }

    @Test
    fun `a comment written here and not yet confirmed says so`() {
        val local = LogEvent(seq = LOCAL_SEQ, at = 5, actor = "u1", kind = "comment.created", issueKey = "ZIR-1", payload = json("""{"id":"local-1","body":"x","mentions":[]}"""))
        assertEquals(listOf(true), applyEvent(withIssue(), local).comments.getValue("ZIR-1").map { it.local })
    }

    @Test
    fun `a deleted issue takes its comments, and its restore brings them back without the rows' seq`() {
        var r = applyEvents(Replica.EMPTY, listOf(issueCreated("ZIR-1"), issueCreated("ZIR-2"), ev("comment.created", """{"id":"c9","body":"stays","mentions":[]}""", "ZIR-2")))
        r = applyEvent(r, ev("issue.restored", slice("ZIR-3").toString(), "ZIR-3"))
        val restored = listOf(Comment(id = "c1", issueKey = "ZIR-3", authorId = "u1", body = "hi", at = 1_006))
        assertEquals(restored, r.comments["ZIR-3"])
        r = applyEvent(r, ev("issue.deleted", """{"key":"ZIR-3"}""", "ZIR-3"))
        assertEquals(setOf("ZIR-2"), r.comments.keys)
    }

    @Test
    fun `a deleted project takes the comments of its issues, and its restore brings them back`() {
        var r = applyEvents(
            Replica.EMPTY,
            listOf(
                ev("project.created", """{"id":"p1","key":"ZIR","name":"Zirkular"}"""),
                issueCreated("ZIR-1"),
                ev("comment.created", """{"id":"c1","body":"hi","mentions":[]}""", "ZIR-1"),
            ),
        )
        r = applyEvent(r, ev("project.deleted", """{"id":"p1","key":"ZIR","name":"Zirkular","issues":1}"""))
        assertEquals(emptyMap<String, List<Comment>>(), r.comments)
        val payload = buildJsonObject {
            put("id", "p1")
            put("project", ZkJson.encodeToJsonElement(Project.serializer(), restoredProject))
            put("epics", JsonArray(emptyList()))
            put("issues", JsonArray(listOf(slice("ZIR-1"))))
        }
        r = applyEvent(r, ev("project.restored", payload.toString()))
        assertEquals(listOf("c1"), r.comments.getValue("ZIR-1").map { it.id })
    }

    @Test
    fun `a settled text is a kind this build knows and it changes nothing but the seq`() {
        val base = withIssue()
        val settled = ev("issue.text_settled", """{"fields":["description"]}""", "ZIR-1")
        assertTrue(isKnownKind(settled.kind))
        assertEquals(base.copy(seq = settled.seq), applyEvent(base, settled))
    }

    @Test
    fun `a member's own inbox marks are a kind this build knows and the replica keeps nothing of them`() {
        val marked = ev("inbox.marked", """{"read":["r1"]}""")
        assertTrue(isKnownKind(marked.kind))
        assertEquals(Replica.EMPTY.copy(seq = marked.seq), applyEvent(Replica.EMPTY, marked))
    }

    @Test
    fun `a replica reads back from its own json as it was`() {
        val r = applyEvents(
            withIssue(),
            listOf(
                ev("request.created", APPROVAL_REQUEST, "ZIR-1", actor = "a1"),
                ev("request.answered", """{"id":"r1","values":$CHOICE_VALUES}""", "ZIR-1"),
                ev("comment.created", """{"id":"c1","body":"hi","mentions":[]}""", "ZIR-1"),
            ),
        )
        assertEquals(r, ZkJson.decodeFromString(Replica.serializer(), ZkJson.encodeToString(Replica.serializer(), r)))
    }

    private fun snapshot(text: String): Snapshot = ZkJson.decodeFromString(Snapshot.serializer(), text)

    private companion object {
        const val APPROVAL_REQUEST = """{"id":"r1","to":"u2","title":"OK?","blocks":[{"type":"approval","id":"approval"}]}"""
        const val CHOICE = """{"type":"choice","id":"db","options":[{"id":"1","label":"A","recommended":true},{"id":"2","label":"B"}]}"""
        const val DEFINITION = """{"id":"rec1","project_id":"p1","text":"every weekday at 9",
            "rule":"FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0","rule_kind":"rrule",
            "sentence":"Every weekday at 09:00","tz":"Europe/Madrid","starts_at":900,
            "template":{"title":"Daily report","description":"","labels":[],"assignee_id":"u1","epic_id":null,"complexity":null},
            "paused":false,"maker_id":"u1","created_at":900,"updated_at":900}"""
        const val CHOICE_VALUES = """{"db":{"type":"choice","option":"2","label":"B"}}"""
    }
}
