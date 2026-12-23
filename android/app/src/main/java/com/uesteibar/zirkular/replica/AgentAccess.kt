package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ProjectPatch

/*
 * The web's project agent-access rules (web/src/replica/agentAccess.ts, web/src/shell/allowedAgents.tsx).
 */

/** The kind of a person. */
private const val KIND_HUMAN = "human"

/** The first row of the Allowed agents picker. No member has this id. */
const val ALL_AGENTS_ROW = "all-agents"

/** Up to this many issue keys are named in a toast; past it they are counted. */
private const val MAX_NAMED_KEYS = 2

/** A shared project starts open to every agent and a personal one to none. */
fun agentAccess(project: Project): String =
    project.agentAccess ?: if (isPersonal(project)) AgentAccess.SELECTED else AgentAccess.ALL

fun isOpenToAllAgents(project: Project): Boolean = agentAccess(project) == AgentAccess.ALL

/** The agents a restricted project lists that are still active members, in the order they came. */
fun listedAgents(r: Replica, project: Project): List<Member> =
    project.agents.orEmpty().mapNotNull { id -> r.members[id]?.takeIf { (it.revokedAt ?: 0L) == 0L } }

/** The agents that can use a project now. */
fun allowedAgents(r: Replica, project: Project): List<Member> =
    if (isOpenToAllAgents(project)) activeMembers(r, Member.KIND_AGENT) else listedAgents(r, project)

/** Who may change which agents use a project: any human for a shared one, only the owner for a personal one. */
fun choosesAgents(project: Project, me: Member?): Boolean =
    me != null && if (isPersonal(project)) project.ownerId == me.id else !me.isAgent

/** What the picker shows ticked: in an open project, All agents and every agent with it. */
fun pickerSelection(r: Replica, project: Project): List<String> =
    if (isOpenToAllAgents(project)) {
        listOf(ALL_AGENTS_ROW) + activeMembers(r, Member.KIND_AGENT).map { it.id }
    } else {
        project.agents.orEmpty()
    }

/** One pick in the picker: the request, the inverse request, and who can use the project after it. */
data class AgentPick(
    val body: ProjectPatch,
    val undo: ProjectPatch,
    val access: String,
    val agents: List<String>,
    val lost: List<Member>,
    val gained: List<Member>,
)

fun planAgentPick(r: Replica, project: Project, pick: String): AgentPick {
    val before = allowedAgents(r, project)
    val listed = listedAgents(r, project).map { it.id }
    val every = activeMembers(r, Member.KIND_AGENT).map { it.id }
    val open = isOpenToAllAgents(project)
    val restoreList = ProjectPatch(agentAccess = AgentAccess.SELECTED, agents = listed)
    val reopen = ProjectPatch(agentAccess = AgentAccess.ALL)

    fun plan(body: ProjectPatch, undo: ProjectPatch, access: String, agents: List<String>): AgentPick {
        val after = if (access == AgentAccess.ALL) every else agents
        val lost = before.filter { it.id !in after }
        val gained = after.filter { id -> before.none { it.id == id } }.mapNotNull { r.members[it] }
        return AgentPick(
            body = body,
            undo = undo,
            access = access,
            agents = if (access == AgentAccess.ALL) emptyList() else agents,
            lost = lost,
            gained = gained,
        )
    }

    if (pick == ALL_AGENTS_ROW) {
        // Unticking All agents takes nobody out: only the agents that join later stay out.
        return if (open) {
            plan(ProjectPatch(agentAccess = AgentAccess.SELECTED, agents = every), reopen, AgentAccess.SELECTED, every)
        } else {
            plan(reopen, restoreList, AgentAccess.ALL, emptyList())
        }
    }
    // The server keeps every other agent in, the ones that joined a moment ago included.
    if (open) {
        return plan(ProjectPatch(remove = listOf(pick)), reopen, AgentAccess.SELECTED, every.filter { it != pick })
    }
    if (pick in listed) {
        return plan(ProjectPatch(remove = listOf(pick)), ProjectPatch(invite = listOf(pick)), AgentAccess.SELECTED, listed.filter { it != pick })
    }
    return plan(ProjectPatch(invite = listOf(pick)), ProjectPatch(remove = listOf(pick)), AgentAccess.SELECTED, listed + pick)
}

/** Why the server withdraws the questions of someone who can no longer see their project. */
const val ASKER_GONE = "who asked can no longer see the project"

/** What an agent taken out of a project loses there: the issues assigned to it, the claims it holds on others and the questions it has pending. */
data class LostWork(val unassigned: List<String>, val released: List<String>, val withdrawn: List<AgentRequest>)

fun lostWork(r: Replica, projectId: String, agentId: String): LostWork {
    val issues = r.issues.values
        .filter { it.projectId == projectId }
        .sortedWith(compareBy<Issue>({ it.number }, { it.key }))
    return LostWork(
        unassigned = issues.filter { it.assigneeId == agentId }.map { it.key },
        released = issues.filter { it.assigneeId != agentId && it.claim?.member == agentId }.map { it.key },
        withdrawn = r.requests.values.filter {
            it.state == AgentRequest.PENDING && it.from == agentId && r.issues[it.issueKey]?.projectId == projectId
        },
    )
}

private fun namedKeys(keys: List<String>): String =
    if (keys.size > MAX_NAMED_KEYS) "${keys.size} issues" else keys.joinToString(" and ")

/** The toast after a pick. What an agent lost is said, and nothing promises it back: Undo lets the agent in again, no more. */
fun agentPickMessage(r: Replica, project: Project, pick: AgentPick): String {
    val lost = pick.lost.firstOrNull()
    if (lost != null) {
        val work = lostWork(r, project.id, lost.id)
        val parts = buildList {
            if (work.unassigned.isNotEmpty()) add("${namedKeys(work.unassigned)} unassigned")
            if (work.released.isNotEmpty()) add("${namedKeys(work.released)} released")
            val questions = work.withdrawn.size
            if (questions > 0) add("$questions ${if (questions == 1) "question" else "questions"} withdrawn")
        }
        val suffix = if (parts.isNotEmpty()) ". ${parts.joinToString(", ")}" else ""
        return "${lost.short} can no longer use ${project.name}$suffix"
    }
    if (pick.access == AgentAccess.ALL) return "Every agent can use ${project.name}"
    val gained = pick.gained.firstOrNull()
    if (gained != null) return "${gained.short} can use ${project.name}"
    return "New agents will not see ${project.name}"
}

/**
 * Who an issue of this project can go to: every human of a shared project (the owner of a personal one) and the
 * agents that can use it. `null` means everyone.
 */
fun assignablePeople(r: Replica, projectId: String): List<Member>? {
    val project = r.projects[projectId] ?: return null
    if (isPersonal(project)) {
        val owner = project.ownerId?.let { r.members[it] }?.takeIf { (it.revokedAt ?: 0L) == 0L }
        return listOfNotNull(owner) + allowedAgents(r, project)
    }
    if (isOpenToAllAgents(project)) return null
    return activeMembers(r, KIND_HUMAN) + listedAgents(r, project)
}
