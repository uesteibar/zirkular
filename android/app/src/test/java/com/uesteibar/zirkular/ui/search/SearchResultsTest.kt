package com.uesteibar.zirkular.ui.search

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import java.io.File
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `web/src/shell/paletteItems.test.ts` plus projects and recent items. */
class SearchResultsTest {
    private fun issue(n: Int, title: String, updated: Long, projectId: String = "p1") = Issue(
        key = "ZIR-$n",
        projectId = projectId,
        number = n.toLong(),
        title = title,
        status = "todo",
        rank = "a0",
        creatorId = "u1",
        createdAt = 0,
        updatedAt = updated,
    )

    private fun member(id: String, name: String, kind: String = "human", revoked: Long? = null) = Member(
        id = id,
        kind = kind,
        name = name,
        short = name,
        avatar = name.take(1),
        role = if (kind == Member.KIND_AGENT) "Agent" else "Member",
        createdAt = 1,
        revokedAt = revoked,
    )

    private fun project(id: String, key: String, name: String, createdAt: Long = 1, ownerId: String? = null) = Project(
        id = id,
        key = key,
        name = name,
        nextNumber = 1,
        createdAt = createdAt,
        ownerId = ownerId,
    )

    @Test
    fun listsMostRecentlyUpdatedIssuesFirstAndCapsIdleList() {
        val issues = (1..9).associate { n -> "ZIR-$n" to issue(n, "Issue $n", n.toLong()) }
        val res = searchResults(Replica(issues = issues), "u1", "")
        assertEquals(RECENT_ISSUES_LIMIT, res.issues.size)
        assertEquals("ZIR-9", res.issues.first().key)
    }

    @Test
    fun findsIssuesByKeyOrTitleAndMembersAndProjectsWhenTyping() {
        val p1 = project("p1", "ZIR", "Zirkular", createdAt = 2)
        val pOwn = project("p_me", "ADA", "Personal", createdAt = 5, ownerId = "u1")
        val r = Replica(
            projects = mapOf(p1.id to p1, pOwn.id to pOwn),
            issues = mapOf("ZIR-1" to issue(1, "Fix login", 1), "ZIR-2" to issue(2, "Board", 2)),
            members = mapOf("m1" to member("m1", "Ane"), "m2" to member("m2", "Gone", revoked = 5)),
        )
        assertEquals(emptyList<Member>(), searchResults(r, "u1", "").members)
        assertEquals(emptyList<Project>(), searchResults(r, "u1", "").projects)

        assertEquals(listOf("ZIR-1"), searchResults(r, "u1", "login").issues.map { it.key })
        assertEquals(listOf("ZIR-2"), searchResults(r, "u1", "zir-2").issues.map { it.key })
        assertEquals(listOf("m1"), searchResults(r, "u1", "an").members.map { it.id })
        assertEquals(listOf("p1"), searchResults(r, "u1", "zirk").projects.map { it.id })
        assertEquals(listOf("p_me"), searchResults(r, "u1", "ADA").projects.map { it.id })
    }

    @Test
    fun contextualIssueActionsAppearOnlyWhileIssueIsOpen() {
        val r = Replica(issues = mapOf("ZIR-1" to issue(1, "Fix login", 1)))
        assertEquals(emptyList<SearchCommand>(), searchResults(r, "u1", "").issueActions)
        assertEquals(
            listOf(SearchCommandId.EditTitle, SearchCommandId.AddSubIssue, SearchCommandId.DeleteIssue),
            searchResults(r, "u1", "", SearchContext(openIssueKey = "ZIR-1")).issueActions.map { it.id },
        )
        assertEquals(
            emptyList<SearchCommand>(),
            searchResults(r, "u1", "delete", SearchContext(openIssueKey = "ZIR-99")).issueActions,
        )
    }

    @Test
    fun createEpicOfferedOnlyInsideAProject() {
        val p1 = project("p1", "ZIR", "Zirkular")
        val r = Replica(projects = mapOf(p1.id to p1))
        assertEquals(emptyList<SearchCommand>(), searchResults(r, "u1", "epic").create)
        assertEquals(
            listOf(SearchCommandId.CreateEpic),
            searchResults(r, "u1", "epic", SearchContext(projectId = "p1")).create.map { it.id },
        )
    }

    @Test
    fun filtersGoToAndCreateCommandsByLabelAndMatchText() {
        val r = Replica()
        assertEquals(
            listOf(SearchCommandId.GoProjects, SearchCommandId.GoAllProjects),
            searchResults(r, "u1", "go to projects").goTo.map { it.id },
        )
        assertEquals(
            listOf(SearchCommandId.GoMembers, SearchCommandId.GoMembersAndRoles),
            searchResults(r, "u1", "members").goTo.map { it.id },
        )
        assertEquals(listOf(SearchCommandId.CreateProject), searchResults(r, "u1", "create project").create.map { it.id })
        assertEquals(listOf(SearchCommandId.ConnectAgent), searchResults(r, "u1", "agent").create.map { it.id })
    }

    private fun goTo(query: String, context: SearchContext = SearchContext(), replica: Replica = Replica()) =
        searchResults(replica, "u1", query, context).goTo.map { it.id }

    @Test
    fun emptySearchListsThePagesWithoutThoseThatNeedTyping() {
        assertEquals(
            listOf(
                SearchCommandId.GoInbox,
                SearchCommandId.GoPulse,
                SearchCommandId.GoMyIssues,
                SearchCommandId.GoProjects,
                SearchCommandId.GoAllProjects,
                SearchCommandId.GoMembers,
            ),
            goTo(""),
        )
    }

    @Test
    fun everyPageIsFoundByItsName() {
        mapOf(
            "pulse" to SearchCommandId.GoPulse,
            "all projects" to SearchCommandId.GoAllProjects,
            "daily" to SearchCommandId.GoDaily,
            "profile" to SearchCommandId.GoProfile,
            "workspace settings" to SearchCommandId.GoWorkspaceSettings,
            "notification" to SearchCommandId.GoNotificationSettings,
            "device" to SearchCommandId.GoDeviceSettings,
            "roles" to SearchCommandId.GoMembersAndRoles,
        ).forEach { (query, id) -> assertEquals(query, listOf(id), goTo(query)) }
    }

    @Test
    fun theOneInboxAnswersToDecisionsAndMentionsToo() {
        listOf("inbox", "decisions", "mentions", "go to mentions").forEach { query ->
            assertEquals(query, listOf(SearchCommandId.GoInbox), goTo(query))
        }
    }

    @Test
    fun settingsListsEverySettingsPage() {
        assertEquals(
            listOf(
                SearchCommandId.GoWorkspaceSettings,
                SearchCommandId.GoNotificationSettings,
                SearchCommandId.GoDeviceSettings,
            ),
            goTo("settings"),
        )
    }

    @Test
    fun aProjectsPagesAreOfferedOnlyInsideThatProject() {
        val p1 = project("p1", "ZIR", "Zirkular")
        val r = Replica(
            projects = mapOf(p1.id to p1),
            issues = mapOf("ZIR-1" to issue(1, "Fix login", 1)),
        )
        assertEquals(emptyList<SearchCommandId>(), goTo("recurring", replica = r))
        assertEquals(emptyList<SearchCommandId>(), goTo("epics", replica = r))
        assertEquals(emptyList<SearchCommandId>(), goTo("", SearchContext(projectId = "p1"), r).filter { it.name.startsWith("GoRecurring") })

        listOf(SearchContext(projectId = "p1"), SearchContext(openIssueKey = "ZIR-1")).forEach { context ->
            val recurring = searchResults(r, "u1", "recurring", context).goTo.single()
            assertEquals(SearchCommandId.GoRecurring to "p1", recurring.id to recurring.projectId)
            val epics = searchResults(r, "u1", "epics", context).goTo.single()
            assertEquals(SearchCommandId.GoEpics to "p1", epics.id to epics.projectId)
        }
    }

    @Test
    fun recentItemsStoreDeduplicatesAndDropsDeletedOrRevoked() {
        val p1 = project("p1", "ZIR", "Zirkular")
        val i1 = issue(1, "Alpha", 1)
        val m1 = member("m1", "Ada")
        val mRevoked = member("m2", "Old", revoked = 10)
        val r = Replica(
            projects = mapOf(p1.id to p1),
            issues = mapOf(i1.key to i1),
            members = mapOf(m1.id to m1, mRevoked.id to mRevoked),
        )
        val store = RecentItemsStore()
        store.recordIssue("ZIR-1")
        store.recordProject("p1")
        store.recordMember("m1")
        store.recordMember("m2")
        store.recordIssue("ZIR-1")
        store.recordProject("all")

        val resolved = store.resolve(r)
        assertEquals(3, resolved.size)
        assertTrue(resolved[0] is ResolvedRecent.IssueEntry)
        assertTrue(resolved[1] is ResolvedRecent.MemberEntry)
        assertTrue(resolved[2] is ResolvedRecent.ProjectEntry)
    }

    private fun waitingLabels(query: String, waiting: Waiting) =
        searchResults(Replica(), "u1", query, waiting = waiting).waiting.map { it.label }

    @Test
    fun waitingRowsCountWhatTheInboxSegmentsCountAndShowOnlyAboveZero() {
        assertEquals(emptyList<String>(), waitingLabels("", Waiting(0, 0)))
        assertEquals(listOf("1 open decision"), waitingLabels("", Waiting(decisions = 1)))
        assertEquals(listOf("2 open decisions"), waitingLabels("", Waiting(decisions = 2)))
        assertEquals(listOf("1 unread mention"), waitingLabels("", Waiting(mentions = 1)))
        assertEquals(listOf("3 unread mentions"), waitingLabels("", Waiting(mentions = 3)))
        assertEquals(listOf("2 open decisions", "1 unread mention"), waitingLabels("", Waiting(2, 1)))
    }

    @Test
    fun waitingRowsOpenTheInboxSegmentTheyCount() {
        val rows = searchResults(Replica(), "u1", "", waiting = Waiting(1, 1)).waiting
        assertEquals(listOf(InboxSegment.Decisions, InboxSegment.Mentions), rows.map { it.segment })
    }

    @Test
    fun aWaitingRowStaysOnlyWhileTheQueryMatchesItsLabel() {
        val waiting = Waiting(decisions = 2, mentions = 3)
        assertEquals(listOf("2 open decisions"), waitingLabels("OPEN", waiting))
        assertEquals(listOf("3 unread mentions"), waitingLabels("mention", waiting))
        assertEquals(emptyList<String>(), waitingLabels("zzz", waiting))
    }

    @Test
    fun aQueryMatchingOnlyAWaitingRowIsNotNoMatches() {
        assertFalse(searchResults(Replica(), "u1", "open", waiting = Waiting(decisions = 2)).isEmpty)
        assertTrue(searchResults(Replica(), "u1", "open").isEmpty)
    }

    // The Views group: the web is held to the same list.

    @Test
    fun findsTheSameSavedViewsAsTheWeb() {
        val file = ZkJson.parseToJsonElement(File("../parity/view-search.json").readText()).jsonObject
        val projects = ZkJson.decodeFromJsonElement(
            ListSerializer(Project.serializer()),
            JsonArray(file.getValue("projects").jsonArray.map { JsonObject(it.jsonObject + ("next_number" to JsonPrimitive(1))) }),
        )
        val views = ZkJson.decodeFromJsonElement(ListSerializer(SavedView.serializer()), file.getValue("views"))
        val replica = Replica(projects = projects.associateBy { it.id }, views = views.associateBy { it.id })
        val reader = file.getValue("reader").jsonPrimitive.content
        val cases = file.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val context = SearchContext(projectId = case.getValue("current").jsonPrimitive.contentOrNull)
            val found = searchResults(replica, reader, case.getValue("query").jsonPrimitive.content, context).views
            assertEquals(
                case.getValue("name").jsonPrimitive.content,
                case.getValue("found").jsonArray.map { it.jsonPrimitive.content },
                found.map { it.view.id },
            )
        }
    }

    @Test
    fun theProjectOfTheOpenIssueComesFirstAndAViewAloneIsNotNoMatches() {
        val first = project("p1", "ACM", "Acme", createdAt = 1)
        val second = project("p2", "BET", "Beta", createdAt = 2)
        val views = listOf(SavedView("v1", "p1", "Triage"), SavedView("v2", "p2", "Triage"))
        val replica = Replica(
            projects = listOf(first, second).associateBy { it.id },
            views = views.associateBy { it.id },
            issues = mapOf("BET-1" to issue(1, "Other", 1, projectId = "p2")),
        )
        val res = searchResults(replica, "u1", "triage", SearchContext(openIssueKey = "BET-1"))
        assertEquals(listOf("v2", "v1"), res.views.map { it.view.id })
        assertFalse(res.isEmpty)
    }

    @Test
    fun theCurrentProjectIsTheOneBeingReadOrElseThatOfTheOpenIssue() {
        val projects = listOf(project("p1", "ACM", "Acme"), project("p2", "BET", "Beta"))
        val replica = Replica(
            projects = projects.associateBy { it.id },
            issues = mapOf("BET-1" to issue(1, "Other", 1, projectId = "p2")),
        )
        fun current(context: SearchContext) =
            searchResults(replica, "u1", "epics", context).goTo.map { it.projectId }

        assertEquals(listOf("p1"), current(SearchContext(projectId = "p1", openIssueKey = "BET-1")))
        assertEquals(listOf("p2"), current(SearchContext(projectId = "gone", openIssueKey = "BET-1")))
        assertEquals(emptyList<String>(), current(SearchContext(projectId = "gone", openIssueKey = "BET-9")))
        assertEquals(emptyList<String>(), current(SearchContext()))
    }

    // Word-start matching: the web is held to the same list.

    private val wordSearch by lazy { ZkJson.parseToJsonElement(File("../parity/word-search.json").readText()).jsonObject }

    private fun rows(name: String) = wordSearch.getValue(name).jsonArray.map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonObject.number(name: String) = text(name).toLong()

    private fun wordReplica() = Replica(
        projects = rows("projects").map { project(it.text("id"), it.text("key"), it.text("name"), createdAt = it.number("created_at")) }
            .associateBy { it.id },
        issues = rows("issues")
            .map { issue(it.text("key").substringAfter('-').toInt(), it.text("title"), it.number("updated_at"), it.text("project_id")).copy(key = it.text("key")) }
            .associateBy { it.key },
        views = rows("views").map { SavedView(it.text("id"), it.text("project_id"), it.text("name")) }.associateBy { it.id },
        members = rows("members").map { member(it.text("id"), it.text("name")).copy(createdAt = it.number("created_at")) }
            .associateBy { it.id },
    )

    private fun wordResults(query: String): SearchOutput {
        val waiting = wordSearch.getValue("waiting").jsonObject
        return searchResults(wordReplica(), "u1", query, waiting = Waiting(waiting.number("decisions").toInt(), waiting.number("mentions").toInt()))
    }

    @Test
    fun findsByWordStartsWhatTheWebFinds() {
        val cases = rows("cases")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val res = wordResults(case.text("query"))
            val found = mapOf(
                "waiting" to res.waiting.map { it.label },
                "commands" to (res.goTo + res.create + res.issueActions).map { it.matchText },
                "projects" to res.projects.map { it.id },
                "views" to res.views.map { it.view.id },
                "issues" to res.issues.map { it.key },
                "members" to res.members.map { it.id },
            )
            val expected = case.getValue("found").jsonObject
            assertEquals(
                case.text("name"),
                found.keys.associateWith { group -> expected[group]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty() },
                found,
            )
        }
    }

    @Test
    fun aTitleHoldingTheTermAsTypedRanksAboveWhatTheLettersAloneMatch() {
        assertEquals("CAF-1", wordResults("c++").issues.first().key)
    }
}
