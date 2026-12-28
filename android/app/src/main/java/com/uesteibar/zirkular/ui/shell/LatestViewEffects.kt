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

/** What a restore does next. */
internal sealed interface RestoreStep {
    /** Open the page; [watch] it, as the replica may still say it is gone. */
    data class Open(val watch: Boolean) : RestoreStep
    data class GiveWayTo(val list: Place) : RestoreStep
    data object Wait : RestoreStep
    data object Done : RestoreStep
}

/** [list] is what to show in place of the page, null while the replica has what the page names. */
internal fun restoreStep(opened: Boolean, list: Place?, caughtUp: Boolean): RestoreStep = when {
    list == null && !opened -> RestoreStep.Open(watch = !caughtUp)
    !caughtUp -> RestoreStep.Wait
    list != null -> RestoreStep.GiveWayTo(list)
    else -> RestoreStep.Done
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
            val view = latest().takeIf { switched && !linked }
            nav.startOn(view, carry.place, inbox)
            restoring = view?.takeIf { it.page != null }?.let(::Restoring)
        }
        carry.shownWorkspace = workspaceId
        placed = true
    }
    LaunchedEffect(linked) { if (linked) restoring = null }
    LaunchedEffect(restoring, replica.view, replica.caughtUp, entry) {
        val now = restoring ?: return@LaunchedEffect
        restoring = nav.restore(now, now.view.listInstead(replica.view, me), replica.caughtUp, inbox)
    }
    LaunchedEffect(entry, openIssueKey, inbox.segment, placed, restoring) {
        if (!placed) return@LaunchedEffect
        Place.of(nav.currentDestination?.route)?.takeIf(Place::staysOnSwitch)?.let { carry.place = it }
        // The tab under a page still on its way is not where the reader was.
        if (restoring == null) nav.viewOnScreen(openIssueKey, inbox.segment)?.let(onRemember)
    }
}

/** Goes to the tab of [view], on its side of the Inbox; with none remembered, to the place [carried] over. */
private fun NavHostController.startOn(view: LatestView?, carried: Place, inbox: InboxUiState) {
    val at = view?.root ?: carried
    if (at != Place.start) goTo(at)
    if (view?.root == Place.Inbox) inbox.segment = if (view.mentions) InboxSegment.Mentions else InboxSegment.Decisions
}

/** Takes one step of [now], and returns what is left to do. A reader who has moved on is left where they are. */
private fun NavHostController.restore(now: Restoring, list: Place?, caughtUp: Boolean, inbox: InboxUiState): Restoring? {
    if (!now.standsOn(currentBackStackEntry)) return null
    return when (val step = restoreStep(now.pageEntry != null, list, caughtUp)) {
        is RestoreStep.Open -> {
            now.view.route?.let { navigate(it) }
            now.copy(pageEntry = currentBackStackEntry?.id).takeIf { step.watch }
        }
        is RestoreStep.GiveWayTo -> {
            giveWayTo(step.list, now.pageEntry != null, inbox)
            null
        }
        RestoreStep.Wait -> now
        RestoreStep.Done -> null
    }
}

private fun NavHostController.giveWayTo(list: Place, opened: Boolean, inbox: InboxUiState) {
    // Popped first: going to a tab brings back what was on it, the gone page with it.
    if (opened) popBackStack()
    if (list == Place.Inbox) inbox.segment = InboxSegment.Decisions
    goTo(list)
}

private fun NavHostController.viewOnScreen(openIssueKey: String?, segment: InboxSegment): LatestView? {
    val argument = { name: String ->
        openIssueKey.takeIf { name == "key" } ?: currentBackStackEntry?.arguments?.getString(name)
    }
    return latestViewOf(rootPlace(), currentDestination?.route, argument, segment == InboxSegment.Mentions)
}

/** The place under the page on screen. The Inbox is under every other, so it is the answer only when alone. */
private fun NavHostController.rootPlace(): Place = Place.entries.firstOrNull {
    it != Place.start && it.staysOnSwitch && runCatching { getBackStackEntry(it.route) }.isSuccess
} ?: Place.start
