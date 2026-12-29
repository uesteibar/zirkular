package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Drop
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.SetTo
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.byRank
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.ui.projects.suggestKey
import com.uesteibar.zirkular.ui.projects.validKey
import java.text.Normalizer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val FALLBACK_KEYS = listOf("WORK", "FIRST", "MAIN")
private val MARKS = Regex("\\p{M}")

/** Letters for the keys of its issues. The person is not asked: a name of one letter or of another script gets a plain word. */
fun keyFor(name: String, taken: Set<String>): String {
    val suggested = suggestKey(Normalizer.normalize(name, Normalizer.Form.NFD).replace(MARKS, ""))
    return (listOf(suggested) + FALLBACK_KEYS).find { validKey(it) && it !in taken } ?: suggested
}

/** What the person does on the page of the first steps, through the replica. */
class SetUpActions(private val writes: ReplicaWrites, private val onRefused: (String) -> Unit) {
    private val adding = Mutex()

    /** The first project. False when the server did not take it. */
    suspend fun nameProject(name: String): Boolean {
        val taken = writes.view().projects.values.map { it.key }.toSet()
        return writes.createProject(name, keyFor(name, taken)) is WriteResult.Ok
    }

    /** Adds one issue under the ones before it, in the order they were written. False when it was not made. */
    suspend fun addIssue(project: String, title: String): Boolean = adding.withLock {
        val backlog = IssueStatus.Backlog.wire
        val last = projectIssues(writes.view(), project).filter { it.status == backlog }.sortedWith(byRank).lastOrNull()
        when (val made = writes.createIssue(NewIssue(project, title, status = backlog))) {
            is WriteResult.Refused -> {
                onRefused(made.message)
                false
            }
            is WriteResult.Ok -> {
                if (last != null) writes.moveIssue(made.value.key, Drop(backlog, after = last.key))
                true
            }
        }
    }

    /** Gives the agent what they wrote. The page says what happens next. */
    suspend fun giveIssues(s: SetUp) {
        val agent = s.agent ?: return
        for (issue in s.written) {
            val given = writes.updateIssue(issue.key, IssuePatch(assigneeId = SetTo(agent.id)))
            if (given is WriteResult.Refused) return onRefused(given.message)
        }
    }
}
