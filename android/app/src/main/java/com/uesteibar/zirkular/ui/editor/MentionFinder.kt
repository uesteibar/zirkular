package com.uesteibar.zirkular.ui.editor

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.sortedProjects

enum class MentionGroup(val title: String) { People("People"), Projects("Projects"), Issues("Issues") }

/** One row of the `@` list. [token] is what goes into the text: `@{m_…}`, `@{p_…}`, or an issue's bare key. */
data class MentionItem(
    val group: MentionGroup,
    val label: String,
    val token: String,
    /** The quiet text next to the label: "Agent", a project's key. Never searched. */
    val hint: String = "",
    /** Searched along with the label. */
    val search: String? = null,
    val member: Member? = null,
    val projectId: String? = null,
    val issueKey: String? = null,
)

/** The most rows the list shows. With nothing typed, people and projects stay and issues take the cut. */
const val MENTION_MAX_ITEMS = 12

private const val AGENT_HINT = "Agent"
private const val HUMAN = "human"

/** The `@` list: people and agents, then projects, then issues by recent change (the web's `mentionItems`). */
fun mentionItems(r: Replica): List<MentionItem> {
    val people = activeMembers(r, HUMAN) + activeMembers(r, Member.KIND_AGENT)
    return people.map { m ->
        // Two people with the same short name show their full names, so the list can tell them apart.
        val label = if (people.count { it.short == m.short } > 1) m.name else m.short
        MentionItem(MentionGroup.People, label, "@{${m.id}}", hint = if (m.isAgent) AGENT_HINT else "", member = m)
    } + sortedProjects(r).map { p ->
        MentionItem(MentionGroup.Projects, p.name, "@{${p.id}}", hint = p.key, search = p.key, projectId = p.id)
    } + r.issues.values.sortedByDescending { it.updatedAt }.map { i ->
        MentionItem(MentionGroup.Issues, "${i.key} ${i.title}", i.key, issueKey = i.key)
    }
}

/** The rows that match what was typed, by label or by search text, at most [max] of them. */
fun filterMentions(items: List<MentionItem>, query: String, max: Int = MENTION_MAX_ITEMS): List<MentionItem> {
    val q = query.trim().lowercase()
    return items.filter { q.isEmpty() || it.label.lowercase().contains(q) || it.search?.lowercase()?.contains(q) == true }.take(max)
}
