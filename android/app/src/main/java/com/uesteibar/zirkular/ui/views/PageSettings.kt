package com.uesteibar.zirkular.ui.views

import androidx.compose.runtime.Immutable
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.asksForStatus
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.lists.ALL_SCOPE
import com.uesteibar.zirkular.ui.lists.Grouping
import com.uesteibar.zirkular.ui.lists.ListsUiState
import com.uesteibar.zirkular.ui.lists.PROJECT_GROUPINGS
import com.uesteibar.zirkular.ui.lists.ProjectLayout

/** How a page is shown, whoever says so: the open view with your changes, or this phone. */
@Immutable
data class PageDisplay(
    val layout: ProjectLayout = ProjectLayout.List,
    val grouping: Grouping = Grouping.None,
    val dailyGrouping: DailyGrouping = DailyGrouping.Status,
    val showDone: Boolean = false,
    val showCanceled: Boolean = false,
    val subIssues: Boolean = true,
    /** A filter asks for the done issues by name, so they show whatever [showDone] says. */
    val doneAsked: Boolean = false,
    val canceledAsked: Boolean = false,
    /** The Done group as you opened or closed it by its header; null while you did not. */
    val doneFolded: Boolean? = null,
) {
    val doneOpen: Boolean get() = if (doneFolded != null) !doneFolded else showDone || doneAsked
    val canceledOpen: Boolean get() = showCanceled || canceledAsked

    /** What a view made of this page keeps. */
    fun toView(): ViewDisplay = ViewDisplay(layout.wire, grouping.wire, dailyGrouping.wire, showDone, showCanceled, subIssues)
}

/** The filters and the display of a page, and where a change to them goes. */
sealed interface PageSettings {
    val filters: List<ViewFilter>
    val display: PageDisplay

    fun filter(change: (List<ViewFilter>) -> List<ViewFilter>)
    fun selectLayout(next: ProjectLayout)
    fun selectGrouping(next: Grouping)
    fun selectDailyGrouping(next: DailyGrouping)
    fun toggleDone()
    fun toggleCanceled()
    fun toggleSubIssues()

    /** Opens or closes the Done group by its header. */
    fun foldDone()
}

private fun PageDisplay.asked(filters: List<ViewFilter>): PageDisplay = copy(
    doneAsked = asksForStatus(filters, IssueStatus.Done.wire),
    canceledAsked = asksForStatus(filters, IssueStatus.Canceled.wire),
)

/** All issues of a project, or of every project when [projectId] is null: what this phone remembers. */
class DeviceSettings(private val ui: ListsUiState, projectId: String?) : PageSettings {
    private val onAll = projectId == null
    private val scope = projectId ?: ALL_SCOPE

    override val filters: List<ViewFilter> get() = ui.filtersFor(scope)

    override val display: PageDisplay
        get() {
            val shown = PageDisplay(
                layout = ui.layoutFor(scope),
                grouping = ui.groupingFor(onAll),
                dailyGrouping = ui.dailyGroupingFor(scope, singleProject = !onAll),
                showDone = ui.isDoneOpen(scope),
                showCanceled = ui.isCanceledOpen(scope),
                subIssues = ui.showSubIssues,
            ).asked(filters)
            return if (shown.doneAsked) shown.copy(doneFolded = ui.doneFold(scope)) else shown
        }

    override fun filter(change: (List<ViewFilter>) -> List<ViewFilter>) {
        ui.setFilters(scope, change(filters))
        ui.foldDone(scope, null)
    }

    override fun selectLayout(next: ProjectLayout) = ui.selectLayout(scope, next)
    override fun selectGrouping(next: Grouping) = ui.selectGrouping(onAll, next)
    override fun selectDailyGrouping(next: DailyGrouping) = ui.selectDailyGrouping(scope, next)
    override fun toggleDone() = ui.toggleDone(scope)
    override fun toggleCanceled() = ui.toggleCanceled(scope)
    override fun toggleSubIssues() = ui.toggleSubIssues()
    override fun foldDone() = if (display.doneAsked) ui.foldDone(scope, display.doneOpen) else toggleDone()
}

/** A view: what is [saved], as [shown] with your change. Changing it changes nothing on this phone. */
class ViewSettings(private val ui: ListsUiState, private val saved: SavedView, private val shown: SavedView) : PageSettings {
    override val filters: List<ViewFilter> get() = shown.filters

    override val display: PageDisplay
        get() = with(shown.display) {
            PageDisplay(
                layout = layoutOf(this),
                grouping = PROJECT_GROUPINGS.firstOrNull { it.wire == group } ?: Grouping.None,
                dailyGrouping = DailyGrouping.entries.firstOrNull { it.wire == dailyGroup && it != DailyGrouping.Project } ?: DailyGrouping.Status,
                showDone = done,
                showCanceled = canceled,
                subIssues = subIssues,
                doneFolded = ui.doneFold(saved.id),
            ).asked(filters)
        }

    private fun show(change: (ViewDisplay) -> ViewDisplay) = ui.views.show(saved, change)

    override fun filter(change: (List<ViewFilter>) -> List<ViewFilter>) {
        ui.views.filter(saved, change)
        ui.foldDone(saved.id, null)
    }

    override fun selectLayout(next: ProjectLayout) = show { it.copy(layout = next.wire) }
    override fun selectGrouping(next: Grouping) = show { it.copy(group = next.wire) }
    override fun selectDailyGrouping(next: DailyGrouping) = show { it.copy(dailyGroup = next.wire) }

    override fun toggleDone() {
        show { it.copy(done = !it.done) }
        ui.foldDone(saved.id, null)
    }

    override fun toggleCanceled() = show { it.copy(canceled = !it.canceled) }
    override fun toggleSubIssues() = show { it.copy(subIssues = !it.subIssues) }
    override fun foldDone() = ui.foldDone(saved.id, display.doneOpen)
}
