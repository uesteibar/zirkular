package com.uesteibar.zirkular.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import com.uesteibar.zirkular.ui.inbox.InboxUiState

/** A view on its way back: its page opens once the replica has what it names. */
private data class Restoring(val view: LatestView, val pageEntry: String? = null) {
    /** Whether [now] is still where the restore left the reader: on the page, or before it on the tab. */
    fun standsOn(now: NavBackStackEntry?): Boolean =
        if (pageEntry != null) now?.id == pageEntry else now?.destination?.route == view.place
}

/**
 * Where the shell of a workspace starts, and what it remembers of where it is. After a switch it opens the
 * view this workspace was on last, else the place the last workspace was on. A link wins over both.
 */
@Composable
internal fun LatestViewEffects(
    nav: NavHostController,
    carry: ShellCarry,
    inbox: InboxUiState,
    entry: NavBackStackEntry?,
    /** The issue on screen, which the keys may have changed from the one its route opened. */
    openIssueKey: String?,
    replica: ReplicaState,
    workspaceId: String,
    me: String,
    latest: () -> LatestView?,
    onRemember: (LatestView) -> Unit,
    linked: Boolean,
) {
    var placed by rememberSaveable { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<Restoring?>(null) }
    LaunchedEffect(Unit) {
        if (!placed) {
            val switched = carry.shownWorkspace.let { it != null && it != workspaceId }
            val view = if (switched && !linked) latest() else null
            val at = view?.root ?: carry.place
            if (at != Place.start) nav.goTo(at)
            if (view != null && at == Place.Inbox) {
                inbox.segment = if (view.mentions) InboxSegment.Mentions else InboxSegment.Decisions
            }
            restoring = view?.takeIf { it.page != null }?.let(::Restoring)
        }
        carry.shownWorkspace = workspaceId
        placed = true
    }
    LaunchedEffect(linked) { if (linked) restoring = null }
    LaunchedEffect(restoring, replica.view, replica.caughtUp, entry) {
        val now = restoring ?: return@LaunchedEffect
        if (!now.standsOn(nav.currentBackStackEntry)) {
            restoring = null
            return@LaunchedEffect
        }
        val list = now.view.listInstead(replica.view, me)
        if (list == null && now.pageEntry == null) {
            now.view.route?.let(nav::navigate)
            restoring = now.copy(pageEntry = nav.currentBackStackEntry?.id).takeUnless { replica.caughtUp }
        } else if (replica.caughtUp) {
            restoring = null
            if (list != null) {
                // Popped first: going to a tab brings back what was on it, the gone page with it.
                if (now.pageEntry != null) nav.popBackStack()
                if (list == Place.Inbox) inbox.segment = InboxSegment.Decisions
                nav.goTo(list)
            }
        }
    }
    LaunchedEffect(entry, openIssueKey, inbox.segment, placed, restoring) {
        val route = nav.currentDestination?.route
        if (!placed) return@LaunchedEffect
        Place.of(route)?.takeIf(Place::staysOnSwitch)?.let { carry.place = it }
        if (restoring != null) return@LaunchedEffect
        val argument = { name: String ->
            openIssueKey.takeIf { name == "key" } ?: nav.currentBackStackEntry?.arguments?.getString(name)
        }
        latestViewOf(nav.rootPlace(), route, argument, inbox.segment == InboxSegment.Mentions)?.let(onRemember)
    }
}

/** The place under the page on screen. The Inbox is under every other, so it is the answer only when alone. */
private fun NavHostController.rootPlace(): Place = Place.entries.firstOrNull {
    it != Place.start && it.staysOnSwitch && runCatching { getBackStackEntry(it.route) }.isSuccess
} ?: Place.start
