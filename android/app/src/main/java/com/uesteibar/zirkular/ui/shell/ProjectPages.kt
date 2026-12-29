package com.uesteibar.zirkular.ui.shell

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.uesteibar.zirkular.ui.lists.ProjectNav
import com.uesteibar.zirkular.ui.lists.ProjectScreen
import com.uesteibar.zirkular.ui.lists.ProjectTools
import com.uesteibar.zirkular.ui.lists.RowHold
import com.uesteibar.zirkular.ui.newissue.NewIssueOrigin
import com.uesteibar.zirkular.ui.projects.EpicsNav
import com.uesteibar.zirkular.ui.projects.EpicsScreen
import com.uesteibar.zirkular.ui.projects.ProjectMissing
import com.uesteibar.zirkular.ui.recurring.recurringListRoute
import com.uesteibar.zirkular.ui.recurring.recurringRoute
import com.uesteibar.zirkular.ui.views.DeviceSettings
import com.uesteibar.zirkular.ui.views.EpicAt
import com.uesteibar.zirkular.ui.views.epicAt
import com.uesteibar.zirkular.ui.views.onlyEpic
import kotlinx.coroutines.launch

private const val ID = "id"
private const val VIEW_ID = "viewId"
private const val EPIC_ID = "epicId"

/** The pages of a project's issues. One takes the place of another, so that Back leaves the project. */
private val ISSUE_PAGES = setOf(PROJECT_PAGE, VIEW_PAGE)

internal fun projectRoute(projectId: String): String = "project/${Uri.encode(projectId)}"
internal fun viewRoute(projectId: String, viewId: String): String = "${projectRoute(projectId)}/view/${Uri.encode(viewId)}"
internal fun epicsRoute(projectId: String): String = "${projectRoute(projectId)}/epics"

/** Goes to the pages of a project. [isOpen] is false once the shell they are in is gone, with a write still to answer. */
class ProjectRoutes(private val nav: NavHostController, private val isOpen: () -> Boolean) {
    /** A view of the project, or All issues without one, in place of the page of the project that is on screen. */
    fun showIssues(projectId: String, viewId: String? = null) {
        if (!isOpen()) return
        val here = nav.currentBackStackEntry
        val page = here?.destination?.route
        val onProject = page in ISSUE_PAGES && here?.arguments?.getString(ID) == projectId
        if (onProject && here?.arguments?.getString(VIEW_ID) == viewId) return
        nav.navigate(viewId?.let { viewRoute(projectId, it) } ?: projectRoute(projectId)) {
            // An old epic's address only leads on: Back does not return to it.
            if (onProject || page == EPIC_PAGE) popUpTo(here!!.destination.id) { inclusive = true }
        }
    }

    /** All issues of the project with only this epic, in place of the filters it had. */
    fun showEpic(tools: ProjectTools, projectId: String, epicId: String) {
        DeviceSettings(tools.ui, projectId).filter { onlyEpic(epicId) }
        showIssues(projectId)
    }

    fun showEpics(projectId: String) {
        nav.navigate(epicsRoute(projectId)) { launchSingleTop = true }
    }

    /** Back to the project's page if it is under this one, or a new one. */
    fun backToProject(projectId: String) {
        val under = nav.previousBackStackEntry
        val isUnder = under?.destination?.route in ISSUE_PAGES && under?.arguments?.getString(ID) == projectId
        if (isUnder) nav.popBackStack() else showIssues(projectId)
    }

    fun leaveDeleted() {
        if (!nav.popBackStack(Place.Projects.route, inclusive = false)) nav.goTo(Place.Projects)
    }

    fun isHere(entry: NavBackStackEntry): Boolean = nav.currentBackStackEntry?.id == entry.id
}

private typealias Moving = AnimatedContentTransitionScope<NavBackStackEntry>

/** From one pill to another only what is under the pills changes: the page does not fade over itself. */
private fun Moving.staysOnProject(): Boolean =
    initialState.destination.route in ISSUE_PAGES && targetState.destination.route in ISSUE_PAGES &&
        initialState.arguments?.getString(ID) == targetState.arguments?.getString(ID)

private val enter: Moving.() -> EnterTransition? = { if (staysOnProject()) EnterTransition.None else null }
private val exit: Moving.() -> ExitTransition? = { if (staysOnProject()) ExitTransition.None else null }

private fun arguments(vararg names: String) = names.map { navArgument(it) { type = NavType.StringType } }

/** The pages of a project: its issues with their views, its epics, and where the addresses of epics lead. */
fun NavGraphBuilder.projectPages(
    nav: NavHostController,
    routes: ProjectRoutes,
    tools: ProjectTools,
    hold: () -> RowHold,
    onNewIssue: (NewIssueOrigin) -> Unit,
    onTransfer: () -> ((String) -> Unit)?,
) {
    fun navOf(entry: NavBackStackEntry): ProjectNav {
        val id = entry.arguments?.getString(ID).orEmpty()
        return ProjectNav(
            back = { nav.popBackStack() },
            isHere = { routes.isHere(entry) },
            issue = { nav.navigate("issue/$it") },
            view = { routes.showIssues(id, it) },
            epic = { routes.showEpic(tools, id, it) },
            epics = { routes.showEpics(id) },
            agents = { nav.navigate("${projectRoute(id)}/agents") },
            recurring = { nav.navigate(recurringListRoute(id)) },
            recurrence = { project, recurrence -> nav.navigate(recurringRoute(project, recurrence)) },
            newIssue = { due, status, filled -> onNewIssue(NewIssueOrigin(project = id, dueDate = due, status = status, filled = filled)) },
            projectDeleted = routes::leaveDeleted,
            transfer = onTransfer(),
        )
    }
    composable(PROJECT_PAGE, arguments(ID), enterTransition = enter, exitTransition = exit) { entry ->
        ProjectScreen(entry.arguments?.getString(ID).orEmpty(), viewId = null, tools, navOf(entry), hold())
    }
    composable(VIEW_PAGE, arguments(ID, VIEW_ID), enterTransition = enter, exitTransition = exit) { entry ->
        ProjectScreen(entry.arguments?.getString(ID).orEmpty(), entry.arguments?.getString(VIEW_ID), tools, navOf(entry), hold())
    }
    for (page in listOf(EPICS_PAGE, ARCHIVED_PAGE)) {
        composable(page, arguments(ID)) { entry ->
            val to = EpicsNav(
                back = { nav.popBackStack() },
                project = routes::backToProject,
                epic = { project, epic -> routes.showEpic(tools, project, epic) },
                member = { nav.navigate("member/$it") },
                issue = { nav.navigate("issue/$it") },
            )
            EpicsScreen(entry.arguments?.getString(ID).orEmpty(), tools.replica, tools.writes, tools.toasts, tools.writeScope, remember(entry) { to })
        }
    }
    composable(EPIC_PAGE, arguments(ID, EPIC_ID)) { entry ->
        EpicAddress(entry.arguments?.getString(ID).orEmpty(), entry.arguments?.getString(EPIC_ID).orEmpty(), tools, routes) { nav.popBackStack() }
    }
}

/** An epic has no page. Its address shows the project's issues that are in it, once the replica knows it. */
@Composable
private fun EpicAddress(projectId: String, epicId: String, tools: ProjectTools, routes: ProjectRoutes, onBack: () -> Unit) {
    val state by tools.replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val at = epicAt(state.view, projectId, epicId, state.caughtUp)
    LaunchedEffect(at) { if (at == EpicAt.Found) routes.showEpic(tools, projectId, epicId) }
    if (at != EpicAt.Found) {
        ProjectMissing(at == EpicAt.NotFound, state, onRetry = { scope.launch { tools.replica.catchUp() } }, onBack, what = "Epic")
    }
}
