package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val BUGS =
    """{"id":"v_1","project_id":"p1","name":"Bugs","filters":[{"field":"label","op":"is","values":["bug"]}],"display":{"layout":"board","group":"epic","daily_group":"none","done":true,"canceled":true,"sub_issues":false},"rank":"V","maker_id":"u1","created_at":5}"""

class ViewsTest {
    private val bugs = SavedView(
        id = "v_1",
        projectId = "p1",
        name = "Bugs",
        filters = listOf(ViewFilter("label", "is", listOf("bug"))),
        display = ViewDisplay("board", "epic", "none", done = true, canceled = true, subIssues = false),
        rank = "V",
        makerId = "u1",
        createdAt = 5,
    )
    private val events = Events()

    // What a view holds: the server, the web and the phone are held to one list.

    @Test
    fun `a view holds the same issues as on the server and the web`() {
        val file = ZkJson.parseToJsonElement(File("../parity/view-filters.json").readText()).jsonObject
        val issues = file.getValue("issues").jsonArray.map { issueOf(it.jsonObject) }
        val links = ZkJson.decodeFromJsonElement(ListSerializer(IssueLink.serializer()), file.getValue("links"))
        val now = Instant.ofEpochMilli(file.getValue("now").jsonPrimitive.long)
            .atZone(ZoneId.of(file.getValue("zone").jsonPrimitive.content))
        val reader = file.getValue("reader").jsonPrimitive.content
        val cases = file.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val filters = ZkJson.decodeFromJsonElement(ListSerializer(ViewFilter.serializer()), case.getValue("filters"))
            val display = ZkJson.decodeFromJsonElement(ViewDisplay.serializer(), case.getValue("display"))
            assertEquals(
                case.getValue("name").jsonPrimitive.content,
                case.getValue("keys").jsonArray.map { it.jsonPrimitive.content },
                issuesHeld(issues, links, filters, display, reader, now).map { it.key },
            )
        }
    }

    private fun issueOf(row: JsonObject): Issue = ZkJson.decodeFromJsonElement(
        Issue.serializer(),
        JsonObject(
            mapOf(
                "project_id" to JsonPrimitive("p"), "number" to JsonPrimitive(1), "title" to JsonPrimitive("x"),
                "rank" to JsonPrimitive("V"), "creator_id" to JsonPrimitive("m"),
                "created_at" to JsonPrimitive(0), "updated_at" to JsonPrimitive(0),
            ) + row.filterValues { it !is JsonNull },
        ),
    )

    // The replica.

    @Test
    fun `the log makes, changes, deletes and brings back a view`() {
        val made = applyEvents(Replica.EMPTY, listOf(events.ev(Kind.VIEW_CREATED, BUGS)))
        assertEquals(mapOf("v_1" to bugs), made.views)

        val changed = applyEvent(
            made,
            events.ev(
                Kind.VIEW_UPDATED,
                """{"id":"v_1","name":{"from":"Bugs","to":"Late"},"filters":{"from":[],"to":[{"field":"due","op":"is_not","values":["none"]}]},"rank":{"from":"V","to":"k"}}""",
            ),
        )
        assertEquals(
            bugs.copy(name = "Late", filters = listOf(ViewFilter("due", "is_not", listOf("none"))), rank = "k"),
            changed.views["v_1"],
        )
        val shown = applyEvent(changed, events.ev(Kind.VIEW_UPDATED, """{"id":"v_1","display":{"from":{},"to":{"layout":"daily","sub_issues":true}}}"""))
        assertEquals(ViewDisplay(layout = "daily"), shown.views.getValue("v_1").display)

        val gone = applyEvent(shown, events.ev(Kind.VIEW_DELETED, BUGS))
        assertEquals(emptyMap<String, SavedView>(), gone.views)
        assertEquals(mapOf("v_1" to bugs), applyEvent(gone, events.ev(Kind.VIEW_RESTORED, BUGS)).views)
    }

    @Test
    fun `a project takes its views with it and brings them back`() {
        val project = """{"id":"p1","key":"ZIR","name":"Zirkular","next_number":1,"created_at":1}"""
        val other = bugs.copy(id = "v_2", projectId = "p2")
        val start = Replica(projects = mapOf("p1" to newProject("p1")), views = mapOf("v_1" to bugs, "v_2" to other))

        val gone = applyEvent(start, events.ev(Kind.PROJECT_DELETED, """{"id":"p1"}"""))
        assertEquals(mapOf("v_2" to other), gone.views)
        val back = applyEvent(gone, events.ev(Kind.PROJECT_RESTORED, """{"id":"p1","project":$project,"views":[$BUGS]}"""))
        assertEquals(setOf(bugs, other), back.views.values.toSet())
    }

    @Test
    fun `a server older than views gives none`() {
        assertEquals(emptyMap<String, SavedView>(), fromSnapshot(ZkJson.decodeFromString(Snapshot.serializer(), """{"seq":3}""")).views)
        assertEquals(mapOf("v_1" to bugs), fromSnapshot(ZkJson.decodeFromString(Snapshot.serializer(), """{"seq":3,"views":[$BUGS]}""")).views)
    }

    @Test
    fun `the views of a project are in the order of their ranks`() {
        val r = Replica(
            views = listOf(bugs.copy(id = "last", rank = "k"), bugs.copy(id = "first", rank = "a1"), bugs.copy(id = "far", projectId = "p2"))
                .associateBy { it.id },
        )
        assertEquals(listOf("first", "last"), projectViews(r, "p1").map { it.id })
    }
}
