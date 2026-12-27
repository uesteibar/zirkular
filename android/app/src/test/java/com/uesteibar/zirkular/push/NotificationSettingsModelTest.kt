package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.NotificationSettings
import com.uesteibar.zirkular.api.NotificationSettingsPatch
import com.uesteibar.zirkular.api.QuietHours
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSettingsModelTest {
    private val start = NotificationSettings(quiet = QuietHours(false, "22:00", "08:00", false, "Europe/Madrid"))

    private class Fake(var server: NotificationSettings) : NotificationSettingsBackend {
        val patches = mutableListOf<NotificationSettingsPatch>()
        var fail: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun get() = server

        override suspend fun patch(patch: NotificationSettingsPatch): NotificationSettings {
            patches += patch
            gate?.await()
            fail?.let { throw it }
            server = server.copy(
                requests = patch.requests ?: server.requests,
                mentions = patch.mentions ?: server.mentions,
                replies = patch.replies ?: server.replies,
                due = patch.due ?: server.due,
                quiet = server.quiet.copy(
                    enabled = patch.quietEnabled ?: server.quiet.enabled,
                    from = patch.quietFrom ?: server.quiet.from,
                    to = patch.quietTo ?: server.quiet.to,
                    weekend = patch.quietWeekend ?: server.quiet.weekend,
                    tz = patch.tz,
                ),
            )
            return server
        }
    }

    @Test
    fun `nothing shows until the settings are loaded`() = runTest {
        val model = NotificationSettingsModel(Fake(start)) { "Europe/Madrid" }
        assertNull(model.state.value.settings)

        model.load()

        assertEquals(start, model.state.value.settings)
    }

    @Test
    fun `a change is saved with this phone's zone and the server's answer is what shows`() = runTest {
        val backend = Fake(start)
        val model = NotificationSettingsModel(backend) { "America/Lima" }
        model.load()

        model.change(mentions = false)

        assertEquals("America/Lima", backend.patches.single().tz)
        assertEquals(false, backend.patches.single().mentions)
        assertFalse(model.state.value.settings!!.mentions)
        assertEquals("America/Lima", model.state.value.settings!!.quiet.tz)
        assertFalse(model.state.value.saving)
    }

    @Test
    fun `the quiet hours switch, times and weekend each save`() = runTest {
        val backend = Fake(start)
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }
        model.load()

        model.change(quietEnabled = true)
        model.change(quietFrom = "21:00")
        model.change(quietTo = "07:30")
        model.change(quietWeekend = true)

        assertEquals(QuietHours(true, "21:00", "07:30", true, "Europe/Madrid"), model.state.value.settings!!.quiet)
    }

    @Test
    fun `the new value shows at once and controls wait while it saves`() = runTest {
        val backend = Fake(start).apply { gate = CompletableDeferred() }
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }
        model.load()

        val saving = async(start = CoroutineStart.UNDISPATCHED) { model.change(replies = false) }

        assertTrue(model.state.value.saving)
        assertFalse(model.state.value.settings!!.replies)
        model.change(requests = false) // ignored: one save at a time
        backend.gate!!.complete(Unit)
        saving.await()
        assertEquals(1, backend.patches.size)
        assertTrue(model.state.value.settings!!.requests)
    }

    @Test
    fun `a save the server refuses goes back to what was there and says why`() = runTest {
        val backend = Fake(start).apply { fail = ApiException(400, "invalid", "From and to must differ") }
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }
        model.load()

        model.change(quietEnabled = true)

        assertEquals(start, model.state.value.settings)
        assertEquals("From and to must differ", model.state.value.problem)
        assertFalse(model.state.value.saving)
    }

    @Test
    fun `due times turns off and on`() = runTest {
        val backend = Fake(start)
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }
        model.load()

        model.change(due = false)

        assertEquals(false, backend.patches.single().due)
        assertFalse(model.state.value.settings!!.due)
    }

    @Test
    fun `a server from before reminders refuses due times, which goes back to on and says why`() = runTest {
        val why = "unknown field `due`, expected one of `requests`, `mentions`, `replies`, `quiet`"
        val backend = Fake(start).apply { fail = ApiException(400, "invalid", why) }
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }
        model.load()

        model.change(due = false)

        assertTrue(model.state.value.settings!!.due)
        assertEquals(why, model.state.value.problem)
    }

    @Test
    fun `a load that fails says so and a later one clears it`() = runTest {
        val backend = object : NotificationSettingsBackend {
            var fail = true
            override suspend fun get(): NotificationSettings = if (fail) throw ApiException(500, "x", "Server error") else start
            override suspend fun patch(patch: NotificationSettingsPatch) = start
        }
        val model = NotificationSettingsModel(backend) { "Europe/Madrid" }

        model.load()
        assertEquals("Server error", model.state.value.problem)
        assertNull(model.state.value.settings)

        backend.fail = false
        model.load()
        assertNull(model.state.value.problem)
        assertEquals(start, model.state.value.settings)
    }
}
