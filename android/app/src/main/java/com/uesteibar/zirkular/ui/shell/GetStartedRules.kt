package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.allowedAgents
import com.uesteibar.zirkular.replica.isOpenToAllAgents
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.replica.sortedProjects

/*
 * The web's rules of "Get started" (web/src/shell/getStarted.ts): the three steps from no agent to an agent at
 * work, each read from the replica.
 */

enum class Step { Connect, Project, Issue }

data class GetStartedStep(val id: Step, val done: Boolean)

/** Who the steps are about: [owner] of the workspace, whose agents include those nobody is known to have connected. */
data class Person(val me: String, val owner: Boolean)

/** What this phone remembers of the steps: put away for good, or done once. */
enum class GetStartedMark(val wire: String) { Hidden("hidden"), Finished("finished") }

/** A new issue for this agent in this project. */
data class IssuePicks(val assignee: String, val project: String)

fun myAgents(r: Replica, person: Person): List<Member> = activeMembers(r, Member.KIND_AGENT).filter {
    if (it.connectedBy.isNullOrEmpty()) person.owner else it.connectedBy == person.me
}

private fun sharedProjects(r: Replica) = sortedProjects(r).filter { !isPersonal(it) }

private fun canUse(r: Replica, project: Project, agent: Member) = allowedAgents(r, project).any { it.id == agent.id }

fun getStartedSteps(r: Replica, person: Person): List<GetStartedStep> {
    val mine = myAgents(r, person)
    val ids = mine.map { it.id }.toSet()
    fun serves(p: Project) = if (mine.isEmpty()) isOpenToAllAgents(p) else mine.any { canUse(r, p, it) }
    return listOf(
        GetStartedStep(Step.Connect, mine.isNotEmpty()),
        GetStartedStep(Step.Project, sharedProjects(r).any(::serves)),
        GetStartedStep(Step.Issue, r.issues.values.any { it.assigneeId in ids }),
    )
}

/** The step to take now; null when all are done. */
fun nextStep(steps: List<GetStartedStep>): Step? = steps.firstOrNull { !it.done }?.id

/** A replica still on its way would show open steps that are done. */
fun showsGetStarted(steps: List<GetStartedStep>, mark: GetStartedMark?, caughtUp: Boolean): Boolean =
    caughtUp && mark == null && nextStep(steps) != null

/** Whether to remember that they were all done, so that they do not come back. [steps] are of what the server confirmed. */
fun finishesGetStarted(steps: List<GetStartedStep>, mark: GetStartedMark?, caughtUp: Boolean): Boolean =
    caughtUp && mark == null && nextStep(steps) == null

/** The steps the menu offers now, or null for no group. [marks] is null until it is read from this phone. */
fun shownSteps(view: Replica, caughtUp: Boolean, person: Person, marks: Map<String, GetStartedMark>?, key: String): List<GetStartedStep>? {
    if (marks == null) return null
    val steps = getStartedSteps(view, person)
    return steps.takeIf { showsGetStarted(it, marks[key], caughtUp) }
}

/** A shared project before a personal one, then the first of [agents] that can use it. */
fun firstIssuePicks(r: Replica, agents: List<Member>): IssuePicks? {
    val projects = sharedProjects(r) + sortedProjects(r).filter(::isPersonal)
    return projects.firstNotNullOfOrNull { p ->
        agents.firstOrNull { canUse(r, p, it) }?.let { IssuePicks(assignee = it.id, project = p.id) }
    }
}

/** What the connect sheet offers next for the [agent] that just joined; null when no step is open. */
fun joinedOffer(r: Replica, person: Person, agent: Member): Step? = when {
    nextStep(getStartedSteps(r, person)) == null -> null
    sharedProjects(r).any { canUse(r, it, agent) } -> Step.Issue
    else -> Step.Project
}
