package com.uesteibar.zirkular.ui.workspaces

import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import org.junit.Assert.assertEquals
import org.junit.Test

class NewsSegmentTest {
    @Test
    fun `going to what is new opens the side of the Inbox that has it, and stays on the side on screen when both do`() {
        fun landing(unread: Int, pending: Int, from: InboxSegment) =
            newsSegment(WorkspaceWaiting("home", "Home", "owner", unread = unread, pending = pending), from)

        assertEquals(InboxSegment.Mentions, landing(unread = 2, pending = 0, from = InboxSegment.Decisions))
        assertEquals(InboxSegment.Decisions, landing(unread = 0, pending = 1, from = InboxSegment.Mentions))
        assertEquals(InboxSegment.Mentions, landing(unread = 1, pending = 1, from = InboxSegment.Mentions))
        assertEquals(InboxSegment.Decisions, landing(unread = 1, pending = 1, from = InboxSegment.Decisions))
    }
}
