package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The web has no test file for waiting.ts: these are the cases its one rule has. */
class WaitingTest {
    private val waiting = IssueStatus.Waiting.wire
    private val todo = IssueStatus.Todo.wire

    @Test
    fun `a move into Waiting asks for the note`() {
        assertTrue(entersWaiting(newIssue(status = todo), waiting))
    }

    @Test
    fun `an issue already waiting, another status, or no change of status asks for none`() {
        assertFalse(entersWaiting(newIssue(status = waiting), waiting))
        assertFalse(entersWaiting(newIssue(status = todo), IssueStatus.Done.wire))
        assertFalse(entersWaiting(newIssue(status = todo), null))
    }
}
