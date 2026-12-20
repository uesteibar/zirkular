package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun member(id: String, name: String, short: String, kind: String = "human", at: Long = 0) =
    Member(id = id, kind = kind, name = name, short = short, avatar = "X", createdAt = at)

private fun project(id: String, key: String, name: String, at: Long = 1) = Project(id = id, key = key, name = name, nextNumber = 1, createdAt = at)

private fun issue(key: String, updatedAt: Long, title: String = "Issue $key") = Issue(
    key = key, projectId = "p_1", number = key.substringAfter('-').toLong(), title = title, status = "todo", rank = "V",
    creatorId = "a", createdAt = updatedAt, updatedAt = updatedAt,
)

private fun replica(members: List<Member> = emptyList(), projects: List<Project> = emptyList(), issues: List<Issue> = emptyList()) =
    Replica(members = members.associateBy { it.id }, projects = projects.associateBy { it.id }, issues = issues.associateBy { it.key })

class MentionFinderTest {
    @Test
    fun `shows the short name of each person`() {
        val labels = mentionItems(replica(listOf(member("m_a", "Ane Goikoetxea", "Ane"), member("m_u", "Unai Esteibar", "Unai")))).map { it.label }
        assertEquals(listOf("Ane", "Unai"), labels.sorted())
    }

    @Test
    fun `shows full names when two people share a short name`() {
        val labels = mentionItems(
            replica(listOf(member("m_a", "Unai Esteibar", "Unai"), member("m_b", "Unai Garcia", "Unai"), member("m_c", "Ane Goikoetxea", "Ane"))),
        ).map { it.label }
        assertEquals(listOf("Ane", "Unai Esteibar", "Unai Garcia"), labels.sorted())
    }

    @Test
    fun `lists people then agents, then projects, then issues, and writes the wire token of each`() {
        val items = mentionItems(
            replica(
                members = listOf(member("m_bot", "Robo", "Robo", kind = "agent", at = 1), member("m_1", "Ane", "Ane", at = 2)),
                projects = listOf(project("p_1", "ZIR", "Tracker")),
                issues = listOf(issue("ZIR-1", 5)),
            ),
        )
        assertEquals(
            listOf(
                Triple(MentionGroup.People, "Ane", "@{m_1}"),
                Triple(MentionGroup.People, "Robo", "@{m_bot}"),
                Triple(MentionGroup.Projects, "Tracker", "@{p_1}"),
                Triple(MentionGroup.Issues, "ZIR-1 Issue ZIR-1", "ZIR-1"),
            ),
            items.map { Triple(it.group, it.label, it.token) },
        )
        assertEquals("Agent", items.first { it.label == "Robo" }.hint)
        assertEquals("ZIR", items.first { it.label == "Tracker" }.hint)
    }

    @Test
    fun `a project is found by its key, an issue by its key or its title, and the hint is never searched`() {
        val items = mentionItems(
            replica(
                members = listOf(member("m_bot", "Robo", "Robo", kind = "agent")),
                projects = listOf(project("p_1", "ZIR", "Zirkular")),
                issues = listOf(issue("ZIR-1", 5, "Login page"), issue("APP-2", 4, "Zir sync")),
            ),
        )
        assertEquals(listOf("p_1"), filterMentions(items, "zir").mapNotNull { it.projectId }.take(1))
        assertEquals(listOf("ZIR-1", "APP-2"), filterMentions(items, "zir").mapNotNull { it.issueKey })
        assertEquals(listOf("ZIR-1"), filterMentions(items, "login").mapNotNull { it.issueKey })
        assertTrue(filterMentions(items, "agent").isEmpty())
    }

    @Test
    fun `keeps people and projects under the cap when there are many issues`() {
        val issues = List(30) { issue("ZIR-${it + 1}", it.toLong()) }
        val items = mentionItems(replica(listOf(member("m_1", "Ane", "Ane")), listOf(project("p_1", "ZIR", "Zirkular")), issues))
        val shown = filterMentions(items, "")
        assertEquals(MENTION_MAX_ITEMS, shown.size)
        assertEquals(12, MENTION_MAX_ITEMS)
        assertTrue(shown.any { it.token == "@{m_1}" } && shown.any { it.token == "@{p_1}" })
        assertEquals("ZIR-30", shown.first { it.group == MentionGroup.Issues }.issueKey)
    }

    @Test
    fun `the cap holds after filtering too`() {
        val issues = List(30) { issue("ZIR-${it + 1}", it.toLong(), "bug $it") }
        assertEquals(12, filterMentions(mentionItems(replica(issues = issues)), "bug").size)
    }
}
