package com.uesteibar.zirkular.ui.setup

import android.net.Uri
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import com.uesteibar.zirkular.ui.inbox.InboxUiState
import com.uesteibar.zirkular.ui.issue.issueRoute
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.shell.PROJECT_PAGE
import com.uesteibar.zirkular.ui.shell.projectRoute
import com.uesteibar.zirkular.ui.shell.Place
import com.uesteibar.zirkular.ui.shell.goTo

/**
 * The project whose board opens on its Done column at the end, or null. It is [project]'s board when that is the screen,
 * or when the page of the steps is over it. [current] and [under] are the project ids of the boards on the screen and
 * under it, null for any other screen.
 */
internal fun doneBoardId(project: String?, onPage: Boolean, current: String?, under: String?): String? =
    project?.takeIf { it == current || (onPage && it == under) }

/** Where the steps lead. The page itself never stays under what it opens. */
class SetUpGo(private val nav: NavHostController, private val inboxUi: InboxUiState, private val listsUi: ListsUiState) {
    private val isOnPage get() = nav.currentDestination?.route == Place.GetStarted.route

    fun page() = nav.navigate(Place.GetStarted.route) { launchSingleTop = true }

    /**
     * At the end, the board of [project] opens on its Done column when it is the screen, or when the page of the steps
     * is over it. Any other screen is left as it is.
     */
    fun showDoneOnBoard(project: Project?) {
        val id = doneBoardId(
            project = project?.id,
            onPage = isOnPage,
            current = boardOf(nav.currentBackStackEntry),
            under = boardOf(nav.previousBackStackEntry),
        ) ?: return
        listsUi.selectBoardColumn(id, IssueStatus.Done.wire)
    }

    private fun boardOf(entry: NavBackStackEntry?): String? =
        entry?.takeIf { it.destination.route == PROJECT_PAGE }?.arguments?.getString("id")

    fun close() {
        if (isOnPage) nav.popBackStack()
    }

    fun inbox() {
        inboxUi.segment = InboxSegment.Decisions
        root(Place.Inbox)
    }

    fun question(id: String) {
        if (isOnPage) inbox()
        nav.navigate("request/${Uri.encode(id)}")
    }

    fun issue(key: String) {
        close()
        nav.navigate(issueRoute(key))
    }

    /** Without a [project], the list of them. */
    fun project(project: Project?) {
        root(Place.Projects)
        if (project != null) nav.navigate(projectRoute(project.id))
    }

    /** A tab comes back with the pages that were opened over it; this is the tab alone. */
    private fun root(place: Place) {
        nav.goTo(place)
        nav.popBackStack(place.route, inclusive = false)
    }
}
