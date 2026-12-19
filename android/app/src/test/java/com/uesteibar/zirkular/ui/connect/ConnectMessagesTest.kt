package com.uesteibar.zirkular.ui.connect

import com.uesteibar.zirkular.api.ApiException
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectMessagesTest {
    @Test
    fun `a server's error reads as a sentence`() {
        val used = ApiException(
            status = 401,
            code = "unauthenticated",
            message = "this pairing code was already used; make a new one with Connect a phone on your profile",
        )

        assertEquals(
            "This pairing code was already used; make a new one with Connect a phone on your profile.",
            ConnectViewModel.describe(used, SERVER),
        )
    }

    @Test
    fun `a server's error that already ends a sentence keeps its stop`() {
        val wrong = ApiException(status = 401, code = "unauthenticated", message = "Wrong email or password.")

        assertEquals("Wrong email or password.", ConnectViewModel.describe(wrong, SERVER))
    }

    private companion object {
        const val SERVER = "http://zk.example.test:4000"
    }
}
