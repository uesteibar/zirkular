package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.replica.WriteHarness
import com.uesteibar.zirkular.replica.answerWith
import com.uesteibar.zirkular.replica.made
import com.uesteibar.zirkular.replica.ranked
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetUpActionsTest {
    @Test
    fun `the key of the first project is made from its name, and is always one the server takes`() {
        assertEquals("OB", keyFor("Ortega Bikes", emptySet()))
        assertEquals("CAF", keyFor("Café", emptySet()))
        assertEquals("WORK", keyFor("X", emptySet()))
        assertEquals("WORK", keyFor("自転車", emptySet()))
        assertEquals("FIRST", keyFor("X", setOf("WORK")))
        assertEquals("WORK", keyFor("Ortega Bikes", setOf("OB")))
    }

    @Test
    fun `issues go under the ones before them, one after the other`() = runTest {
        val app = WriteHarness(this, listOf(made(1, 1, status = "backlog")))
        val actions = SetUpActions(app.writes) {}
        val second = backgroundScope.async { actions.addIssue("p1", "Fix the Contact link") }
        val third = backgroundScope.async { actions.addIssue("p1", "Write the price list") }
        runCurrent()
        assertEquals("the second waits for its turn", 1, app.sent.size)

        val two = made(2, 2, status = "backlog", rank = "A")
        app.receive(two)
        app.answer(0, answerWith(app.view.issues.getValue("ACME-2"), two))
        assertEquals("the new one goes under the first", listOf("ACME-1", "ACME-2"), app.column("backlog"))
        app.answer(1, answerWith(ranked(3, "ACME-2", "Z")))
        assertTrue(second.await())
        assertTrue("then the next one", app.sent[2].contains("Write the price list"))
        third.cancel()
    }
}
