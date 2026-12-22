package com.uesteibar.zirkular.ui.ctxmenu

import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CtxMenuTest {
    private class FakeToaster : Toaster {
        data class Entry(val message: String, val undo: (() -> Unit)?)
        val shown = mutableListOf<Entry>()
        override fun show(message: String, undo: (() -> Unit)?) {
            shown += Entry(message, undo)
        }
    }

    @Test
    fun `menu groups and items match the web context menu order`() {
        assertEquals(3, CTX_MENU_GROUPS.size)
        assertEquals(
            listOf("Status", "Assignee", "Labels", "Epic", "Complexity", "Make sub-issue of…", "Move to project…"),
            CTX_MENU_GROUPS[0].map { it.label },
        )
        assertEquals(
            listOf(
                Property.Status,
                Property.Assignee,
                Property.Labels,
                Property.Epic,
                Property.Complexity,
                Property.Parent,
            ),
            CTX_MENU_GROUPS[0].dropLast(1).map { (it.action as CtxMenuAction.Pick).property },
        )
        // The move has a picker of its own, and the server must be there for it.
        assertEquals(CtxMenuAction.MoveToProject, CTX_MENU_GROUPS[0].last().action)
        assertTrue(CTX_MENU_GROUPS[0].last().requiresOnline)
        assertTrue(CTX_MENU_GROUPS[0].all { it.hasChevron && !it.destructive })

        assertEquals(listOf("Copy link", "Copy key"), CTX_MENU_GROUPS[1].map { it.label })
        assertTrue(CTX_MENU_GROUPS[1].all { !it.hasChevron && !it.destructive })

        assertEquals(listOf("Delete issue"), CTX_MENU_GROUPS[2].map { it.label })
        assertTrue(CTX_MENU_GROUPS[2].single().destructive)
        assertFalse(CTX_MENU_GROUPS[2].single().hasChevron)
    }

    @Test
    fun `offline disables delete while keeping copy and pickers openable`() {
        val flat = CTX_MENU_GROUPS.flatten()
        assertTrue(flat.all { it.isEnabled(writeRefusedReason = null) })

        val offline = "Offline"
        assertFalse(flat.first { it.id == "delete" }.isEnabled(offline))
        assertTrue(flat.first { it.id == "link" }.isEnabled(offline))
        assertTrue(flat.first { it.id == "key" }.isEnabled(offline))
        assertTrue(flat.first { it.id == "status" }.isEnabled(offline))
    }

    @Test
    fun `a claim disables the move row alone and says why on it`() {
        val hold = "Scout is working on it"
        val flat = CTX_MENU_GROUPS.flatten()

        assertEquals(listOf("project"), flat.filterNot { it.isEnabled(writeRefusedReason = null, moveHold = hold) }.map { it.id })
        assertEquals(listOf("project" to hold), flat.mapNotNull { entry -> entry.note(hold)?.let { entry.id to it } })
        assertTrue(flat.all { it.note(moveHold = null) == null })
    }

    @Test
    fun `long press threshold matches web 520ms and respects longer system accessibility delay`() {
        assertEquals(520L, effectiveLongPressMs(400L))
        assertEquals(520L, effectiveLongPressMs(500L))
        assertEquals(1000L, effectiveLongPressMs(1000L))
    }

    @Test
    fun `issue link strips trailing slash`() {
        assertEquals("http://example.test:7799/issue/ZIR-42", issueLinkUrl("http://example.test:7799/", "ZIR-42"))
        assertEquals("https://z.example.test/issue/ZIR-42", issueLinkUrl("https://z.example.test", "ZIR-42"))
    }

    @Test
    fun `placement prefers popover below, then above, and falls back to sheet when neither fits`() {
        val menuH = 430f
        val gap = 8f
        val safeTop = 48f
        val safeBottom = 860f

        // Near top -> fits below
        val top = chooseCtxMenuPlacement(
            anchorTopPx = 150f,
            anchorBottomPx = 200f,
            pressXPx = 120f,
            viewportWidthPx = 410f,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            menuHeightPx = menuH,
            gapPx = gap,
        )
        assertEquals(CtxMenuPresentation.PopoverBelow, top.presentation)
        assertFalse(top.alignEnd)

        // Near bottom -> doesn't fit below, fits above
        val bottom = chooseCtxMenuPlacement(
            anchorTopPx = 700f,
            anchorBottomPx = 750f,
            pressXPx = 310f,
            viewportWidthPx = 410f,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            menuHeightPx = menuH,
            gapPx = gap,
        )
        assertEquals(CtxMenuPresentation.PopoverAbove, bottom.presentation)
        assertTrue(bottom.alignEnd)

        // Middle of screen -> neither side has 430 dp -> bottom sheet
        val middle = chooseCtxMenuPlacement(
            anchorTopPx = 410f,
            anchorBottomPx = 460f,
            pressXPx = 200f,
            viewportWidthPx = 410f,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            menuHeightPx = menuH,
            gapPx = gap,
        )
        assertEquals(CtxMenuPresentation.Sheet, middle.presentation)

        // Short landscape viewport -> sheet even at top
        val short = chooseCtxMenuPlacement(
            anchorTopPx = 80f,
            anchorBottomPx = 130f,
            pressXPx = 200f,
            viewportWidthPx = 800f,
            safeTopPx = 24f,
            safeBottomPx = 380f,
            menuHeightPx = menuH,
            gapPx = gap,
        )
        assertEquals(CtxMenuPresentation.Sheet, short.presentation)
    }

    @Test
    fun `copyLink and copyKey write to clipboard and report toast status`() = runTest {
        val copied = mutableListOf<Pair<String, String>>()
        val toasts = FakeToaster()
        val actions = CtxMenuActions(
            deleteIssue = { WriteResult.Ok(Unit, emptyList()) },
            restoreIssue = { WriteResult.Ok(Unit, emptyList()) },
            toasts = toasts,
            scope = this,
            clipboard = { label, text ->
                copied += label to text
                true
            },
        )

        actions.copyLink("http://host:8080/", "ZIR-7")
        actions.copyKey("ZIR-7")

        assertEquals(listOf("Link" to "http://host:8080/issue/ZIR-7", "Key" to "ZIR-7"), copied)
        assertEquals(listOf("Link copied", "Key copied"), toasts.shown.map { it.message })

        val failToasts = FakeToaster()
        val failActions = CtxMenuActions(
            deleteIssue = { WriteResult.Ok(Unit, emptyList()) },
            restoreIssue = { WriteResult.Ok(Unit, emptyList()) },
            toasts = failToasts,
            scope = this,
            clipboard = { _, _ -> false },
        )
        failActions.copyKey("ZIR-7")
        assertEquals(listOf("Copy failed"), failToasts.shown.map { it.message })
    }

    @Test
    fun `deleteFromList sends delete immediately and Undo waits for delete then calls restore`() = runTest {
        val gate = CompletableDeferred<WriteResult<Unit>>()
        val calls = mutableListOf<String>()
        val toasts = FakeToaster()
        val actions = CtxMenuActions(
            deleteIssue = { k ->
                calls += "delete:$k"
                gate.await()
            },
            restoreIssue = { k ->
                calls += "restore:$k"
                WriteResult.Ok(Unit, emptyList())
            },
            toasts = toasts,
            scope = this,
            clipboard = { _, _ -> true },
        )

        actions.deleteFromList("ZIR-9")
        runCurrent()
        assertEquals(listOf("delete:ZIR-9"), calls)
        assertEquals("ZIR-9 deleted", toasts.shown.single().message)
        val undo = toasts.shown.single().undo
        assertNotNull(undo)

        // Tap Undo while delete is still in-flight: restore must wait until delete lands.
        undo!!.invoke()
        runCurrent()
        assertEquals(listOf("delete:ZIR-9"), calls)

        gate.complete(WriteResult.Ok(Unit, emptyList()))
        runCurrent()
        assertEquals(listOf("delete:ZIR-9", "restore:ZIR-9"), calls)
    }

    @Test
    fun `refused delete shows server message and Undo does not call restore`() = runTest {
        val calls = mutableListOf<String>()
        val toasts = FakeToaster()
        val actions = CtxMenuActions(
            deleteIssue = { k ->
                calls += "delete:$k"
                WriteResult.Refused("Cannot delete", code = "forbidden")
            },
            restoreIssue = { k ->
                calls += "restore:$k"
                WriteResult.Ok(Unit, emptyList())
            },
            toasts = toasts,
            scope = this,
            clipboard = { _, _ -> true },
        )

        actions.deleteFromList("ZIR-10")
        runCurrent()
        assertEquals(listOf("ZIR-10 deleted", "Cannot delete"), toasts.shown.map { it.message })

        toasts.shown.first().undo!!.invoke()
        runCurrent()
        assertEquals(listOf("delete:ZIR-10"), calls)
    }
}
