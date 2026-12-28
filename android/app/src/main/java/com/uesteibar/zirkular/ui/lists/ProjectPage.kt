package com.uesteibar.zirkular.ui.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.uesteibar.zirkular.replica.FilterReading
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.replica.projectViews
import com.uesteibar.zirkular.replica.withoutSubIssues
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.daily.OccurrencesFetch
import com.uesteibar.zirkular.ui.projects.ProjectActions
import com.uesteibar.zirkular.ui.views.DeviceSettings
import com.uesteibar.zirkular.ui.views.FilledPicks
import com.uesteibar.zirkular.ui.views.PageSettings
import com.uesteibar.zirkular.ui.views.ViewActions
import com.uesteibar.zirkular.ui.views.ViewForm
import com.uesteibar.zirkular.ui.views.ViewSettings
import com.uesteibar.zirkular.ui.views.filledBy
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope

/** What the project pages work with, the same for all of them while a workspace is open. */
@Stable
class ProjectTools(
    val me: String,
    val replica: ReplicaStore,
    val writes: ReplicaWrites,
    val toasts: ZkToastState,
    /** Outlives the page, for what is on its way when it closes. */
    val writeScope: CoroutineScope,
    val ui: ListsUiState,
    val actions: ProjectActions,
    val views: ViewActions,
    val occurrences: OccurrencesFetch?,
    val copyLink: (SavedView) -> Unit,
)

/** Where a project page leads. */
@Stable
class ProjectNav(
    val back: () -> Unit,
    /** Whether the page is still the one on screen, and not on its way out. */
    val isHere: () -> Boolean,
    val issue: (key: String) -> Unit,
    /** Another view of the project in place of the open one; null is All issues. */
    val view: (viewId: String?) -> Unit,
    /** All issues with only this epic. */
    val epic: (epicId: String) -> Unit,
    val epics: () -> Unit,
    val agents: () -> Unit,
    val recurring: () -> Unit,
    val recurrence: (projectId: String, id: String) -> Unit,
    val newIssue: (dueDate: String?, status: String?, filled: FilledPicks) -> Unit,
    val projectDeleted: () -> Unit,
    val transfer: ((projectId: String) -> Unit)?,
)

/** The row a long press is on, and what opens its menu. */
class RowHold(val highlightedKey: String?, val onHold: (CtxMenuAnchor) -> Unit)

/** What is on a project page now: [project] is null in All projects, and [saved] on All issues. */
@Stable
class ProjectPage(
    val state: ReplicaState,
    val me: String,
    val ui: ListsUiState,
    val project: Project?,
    val saved: SavedView?,
    val views: List<SavedView>,
    /** The filters and the display on screen: those of the form while it is open. */
    val settings: PageSettings,
    /** The form of a view is open. */
    val editing: Boolean,
    /** Every issue of the project, for the ones a filter leaves out too. */
    val everyIssue: List<Issue>,
    val issues: List<Issue>,
    val now: ZonedDateTime,
) {
    val replica: Replica get() = state.view
    val projectId: String? get() = project?.id
    val onAll: Boolean get() = project == null

    /** What this phone keeps for the project, such as its day in Daily. */
    val projectScope: String get() = projectId ?: ALL_SCOPE

    /** Whose lanes and groups are folded: each view has its own. */
    val foldScope: String get() = saved?.id ?: projectScope
    val isChanged: Boolean get() = saved != null && ui.views.isChanged(saved)

    /** The bar under the pills: a view while you changed it, and All issues while a filter is on. */
    val hasBar: Boolean get() = if (saved != null) isChanged else ui.filtersFor(projectScope).isNotEmpty()

    /** The number on Filter: how many filters the bar has. The form lists its own. */
    val filterCount: Int get() = if (hasBar && !editing) settings.filters.size else 0
    val canWrite: Boolean get() = state.writeRefusedReason == null

    fun filled(today: LocalDate): FilledPicks =
        project?.let { filledBy(settings.filters, replica, it.id, me, today) } ?: FilledPicks()
}

@Composable
fun rememberProjectPage(
    state: ReplicaState,
    tools: ProjectTools,
    project: Project?,
    saved: SavedView?,
    form: ViewForm?,
    now: ZonedDateTime,
): ProjectPage {
    val view = state.view
    val ui = tools.ui
    val settings = when {
        form != null && project != null -> (saved ?: ViewForm.blank(project.id)).let { ViewSettings(ui, it, form.over(it)) }
        saved != null -> ViewSettings(ui, saved, ui.views.shown(saved))
        else -> DeviceSettings(ui, project?.id)
    }
    val filters = settings.filters
    val subIssues = settings.display.subIssues
    val everyIssue = remember(view, project?.id) { project?.let { projectIssues(view, it.id) } ?: issuesOf(view) }
    val issues = remember(everyIssue, filters, subIssues, view.links, now, tools.me) {
        val reading = FilterReading(tools.me, now)
        val passing = everyIssue.filter { reading.passes(it, filters) }
        if (subIssues) passing else withoutSubIssues(passing, view.links)
    }
    val views = remember(view.views, project?.id) { project?.let { projectViews(view, it.id) }.orEmpty() }
    return ProjectPage(state, tools.me, ui, project, saved, views, settings, form != null, everyIssue, issues, now)
}
