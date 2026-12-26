package com.uesteibar.zirkular.ui.move

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val saving = SaverScope { true }

/** What is left of [state] after Android killed the process: nothing saved is a new one, as `rememberSaveable` has it. */
private fun restored(state: ProjectMoveState): ProjectMoveState =
    with(ProjectMoveState.Saver) { saving.save(state) }?.let(ProjectMoveState.Saver::restore) ?: ProjectMoveState()

class ProjectMoveStateTest {
    @Test
    fun `the picker comes back for its issue`() {
        assertEquals("ACME-7", restored(ProjectMoveState().apply { pick("ACME-7") }).picking)
    }

    @Test
    fun `a closed picker stays closed`() {
        assertNull(restored(ProjectMoveState().apply { pick("ACME-7"); close() }).picking)
    }

    @Test
    fun `a pick that asks about sub-issues leaves no picker behind`() {
        assertNull(restored(ProjectMoveState().apply { pick("ACME-7"); ask(PendingMove("ACME-7", "a", "b")) }).picking)
    }
}
