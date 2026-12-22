package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkDeskTest {
    private val signedIn = SessionState.SignedIn(
        StoredSession("http://s", "t", Member("m1", "human", "Ada", "Ada", "A", createdAt = 0)),
    )
    private val session = MutableStateFlow<SessionState>(signedIn)
    private val opened = mutableListOf<String>()

    private fun TestScope.desk(mine: Set<String> = setOf("home", "work")) =
        LinkDesk(session, { slug -> (slug in mine).also { if (it) opened += slug } }, backgroundScope)

    @Test
    fun `a link into another workspace opens the workspace, then waits for the shell`() = runTest {
        val desk = desk()
        val link = AppLink("work", LinkTarget.Issue("WRK-1"))

        desk.open(link)
        runCurrent()

        assertEquals(listOf("work"), opened)
        assertEquals(link, desk.pending.value)
        desk.taken()
        assertNull(desk.pending.value)
    }

    @Test
    fun `a link without a workspace stays in the one that is open`() = runTest {
        val desk = desk()

        desk.open(AppLink(null, LinkTarget.Issue("ZIR-1")))
        runCurrent()

        assertEquals(emptyList<String>(), opened)
        assertEquals(AppLink(null, LinkTarget.Issue("ZIR-1")), desk.pending.value)
    }

    @Test
    fun `a link into a workspace the reader is not in says so where they are`() = runTest {
        val desk = desk()

        desk.open(AppLink("secret", LinkTarget.Issue("SEC-1")))
        runCurrent()

        assertEquals(AppLink(null, LinkTarget.NotAMember("secret")), desk.pending.value)
    }

    @Test
    fun `a link that opened the app signed out waits for the sign-in`() = runTest {
        session.value = SessionState.SignedOut()
        val desk = desk()
        val link = AppLink("work", LinkTarget.Workspace)

        desk.open(link)
        runCurrent()
        assertNull(desk.pending.value)
        session.value = signedIn
        runCurrent()

        assertEquals(link, desk.pending.value)
    }
}
