package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsEventTest {
    @Test
    fun `a change to the notification settings is known, so it never forces a new snapshot`() {
        assertTrue(isKnownKind(Kind.NOTIFICATIONS_UPDATED))
    }

    @Test
    fun `the replica keeps nothing of it but how far the log has come`() {
        val event = LogEvent(seq = 9, at = 1, actor = "ada", kind = Kind.NOTIFICATIONS_UPDATED)

        assertEquals(Replica.EMPTY.copy(seq = 9), applyEvent(Replica.EMPTY, event))
    }
}
