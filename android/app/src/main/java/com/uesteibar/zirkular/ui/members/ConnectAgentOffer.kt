package com.uesteibar.zirkular.ui.members

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.shell.Person
import com.uesteibar.zirkular.ui.shell.Step
import com.uesteibar.zirkular.ui.shell.joinedOffer

/*
 * What the connect sheet says around the agent that joins, as `web/src/shell/ConnectSheet.tsx` does.
 */

private const val TITLE = "Connect an agent"
private const val READS_FEED = "It reads its feed from now on."
private const val OFFER_PROJECT = "It does not see your personal project. Create one to share with it."
private const val OFFER_ISSUE = "Give it an issue to start with."

/** The sheet's title. With one workspace there is no doubt which one the agent joins. */
fun connectTitle(workspace: String, several: Boolean): String = if (several) "$TITLE to $workspace" else TITLE

/** The agent that appeared after the sheet opened. [known] is null until who was there then is known. */
fun newAgent(members: Map<String, Member>, known: List<String>?): Member? =
    known?.let { members.values.firstOrNull { it.isAgent && (it.revokedAt ?: 0L) == 0L && it.id !in known } }

/** Once an agent is in: with an [offer], its [button] takes the next step of Get started. */
data class JoinedSays(val heading: String, val text: String, val offer: Step? = null, val button: String? = null)

/** [writing]: a New issue is open under the sheet; it is what the person was doing, so nothing else is offered. */
fun joinedSays(view: Replica, person: Person, agent: Member, workspace: String, writing: Boolean): JoinedSays {
    val connected = "${agent.name} is connected"
    return when (val offer = if (writing) null else joinedOffer(view, person, agent)) {
        Step.Project -> JoinedSays(connected, OFFER_PROJECT, offer, "New project")
        Step.Issue -> JoinedSays(connected, OFFER_ISSUE, offer, "New issue")
        Step.Connect, null -> JoinedSays(if (workspace.isEmpty()) connected else "$connected to $workspace", READS_FEED)
    }
}
