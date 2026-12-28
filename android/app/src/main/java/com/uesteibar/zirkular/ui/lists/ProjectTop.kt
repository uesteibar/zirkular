package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkSegmentedTabs
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.newissue.sheetStatus
import com.uesteibar.zirkular.ui.projects.ProjectManagementState
import com.uesteibar.zirkular.ui.projects.ProjectMenuPopover
import com.uesteibar.zirkular.ui.projects.handleProjectMenuAction
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.views.BarAction
import com.uesteibar.zirkular.ui.views.FilterMenuState
import com.uesteibar.zirkular.ui.views.ViewBar
import com.uesteibar.zirkular.ui.views.ViewMenuAction
import com.uesteibar.zirkular.ui.views.ViewMenuItems
import com.uesteibar.zirkular.ui.views.viewMenu
import java.time.LocalDate

/* What is above the issues of a project page: its title, its buttons and menus, its pills and the bar under them. */

private const val ALL_PROJECTS = "All projects"
private const val ALL_ISSUES = "All issues"

/** What the pills, the bar and the menus of a view ask for. */
class ViewPageEvents(
    /** A new view, from what is on screen. */
    val onNew: () -> Unit,
    val onMenu: (SavedView, ViewMenuAction) -> Unit,
)

/** The page's own buttons, and which of their popovers is open. */
class ProjectTopBar(val actions: List<ZkAction>, val popovers: @Composable BoxScope.() -> Unit)

@Composable
fun rememberProjectTopBar(page: ProjectPage, nav: ProjectNav, mgmt: ProjectManagementState, today: LocalDate, on: ViewPageEvents): ProjectTopBar {
    var displayOpen by rememberSaveable { mutableStateOf(false) }
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val actions = buildList {
        add(ZkAction(ZkIcons.SquarePen, "New issue") { askNewIssue(page, nav, today) })
        add(ZkAction(ZkIcons.SlidersHorizontal, "Display") { displayOpen = true })
        if (page.project != null) add(ZkAction(ZkIcons.Ellipsis, "Project menu") { menuOpen = true })
    }
    return ProjectTopBar(actions) {
        Box(Modifier.align(Alignment.BottomEnd)) {
            DisplayPopoverMenu(displayOpen, onDismiss = { displayOpen = false }, page.settings, page.onAll)
            page.project?.let { project ->
                ProjectMenuPopover(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    replica = page.replica,
                    project = project,
                    me = page.replica.members[page.me],
                    writeRefusedReason = page.state.writeRefusedReason,
                    canTransfer = nav.transfer != null,
                    onAction = {
                        handleProjectMenuAction(it, project, mgmt, { nav.agents() }, { nav.epics() }, { nav.recurring() }, nav.transfer)
                    },
                    above = page.saved?.let { open ->
                        { ViewMenuItems(menuOf(page, open), page.canWrite, { menuOpen = false }) { on.onMenu(open, it) } }
                    },
                )
            }
        }
    }
}

/** A new issue starts with the day of Daily or the board's column, and with what the filters give. */
private fun askNewIssue(page: ProjectPage, nav: ProjectNav, today: LocalDate) {
    val layout = page.settings.display.layout
    val column = page.ui.boardColumnFor(page.foldScope).takeIf { layout == ProjectLayout.Board && page.issues.isNotEmpty() }
    nav.newIssue(
        if (layout == ProjectLayout.Daily) isoDay(page.ui.dailySelectedDay(page.projectScope, today)) else null,
        sheetStatus(column),
        page.filled(today),
    )
}

private fun menuOf(page: ProjectPage, view: SavedView): List<ViewMenuAction> =
    viewMenu(page.views.indexOfFirst { it.id == view.id }, page.views.size)

/** The pills, and under them what is changed. */
@Composable
fun ViewPills(page: ProjectPage, filterMenu: FilterMenuState, tools: ProjectTools, nav: ProjectNav, on: ViewPageEvents) {
    var held by rememberSaveable { mutableStateOf<String?>(null) }
    val openAt = page.views.indexOfFirst { it.id == page.saved?.id } + 1
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(page.ui.pillScroll(page.projectScope))
                .padding(start = ZkDimens.page, end = ZkDimens.page, top = 4.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZkSegmentedTabs(
                tabs = listOf(ALL_ISSUES) + page.views.map { it.name },
                selected = openAt,
                onSelect = { at -> if (at != openAt) nav.view(page.views.getOrNull(at - 1)?.id) },
                trailingIcon = ZkIcons.Funnel,
                trailingLabel = "Filter",
                onTrailing = filterMenu::openFields,
                onHold = { at -> held = page.views.getOrNull(at - 1)?.id },
                holdLabel = "View menu",
                overTab = { at ->
                    page.views.getOrNull(at - 1)?.let { view ->
                        Box(Modifier.align(Alignment.BottomStart)) {
                            ZkPopoverMenu(expanded = held == view.id, onDismiss = { held = null }, alignEnd = false) {
                                ViewMenuItems(menuOf(page, view), page.canWrite, { held = null }) { on.onMenu(view, it) }
                            }
                        }
                    }
                },
            )
            if (page.project != null) {
                Spacer(Modifier.width(6.dp))
                ZkIconButton(
                    icon = ZkIcons.Plus,
                    contentDescription = "New view",
                    onClick = on.onNew,
                    look = ZkButtonLook.Plain,
                    size = 32.dp,
                    iconSize = 16.dp,
                    enabled = page.canWrite,
                )
            }
        }
        val settings = page.settings
        ViewBar(
            visible = if (page.saved != null) page.isChanged else tools.ui.filtersFor(page.projectScope).isNotEmpty(),
            replica = page.replica,
            filters = settings.filters,
            actions = barActions(page, tools, on),
            onFilter = settings::filter,
            onOpenValues = filterMenu::openValues,
            onAdd = filterMenu::openFields,
        )
    }
}

private fun barActions(page: ProjectPage, tools: ProjectTools, on: ViewPageEvents): List<BarAction> {
    val saved = page.saved
    val clear = BarAction("Clear") { page.settings.filter { emptyList() } }
    return when {
        saved != null -> listOf(
            BarAction("Save", strong = true, enabled = page.canWrite) { tools.views.save(saved) },
            BarAction("Save as new", enabled = page.canWrite, onClick = on.onNew),
            BarAction("Reset") {
                tools.ui.views.reset(saved.id)
                tools.ui.foldDone(saved.id, null)
            },
        )
        page.onAll -> listOf(clear)
        else -> listOf(BarAction("Save view", strong = true, enabled = page.canWrite, onClick = on.onNew), clear)
    }
}

@Composable
fun RowScope.ProjectCompactTitle(project: Project?) {
    PageIcon(project, compact = true)
    ZkText(project?.name ?: ALL_PROJECTS, style = Zk.type.heading, color = Zk.colors.t1, maxLines = 1)
}

@Composable
fun ProjectHeader(project: Project?) {
    val c = Zk.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 2.dp, bottom = 10.dp)) {
        if (project != null) {
            ZkText(project.key, style = Zk.type.mono, color = c.t3)
            Spacer(Modifier.height(2.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PageIcon(project, compact = false)
            ZkText(project?.name ?: ALL_PROJECTS, Modifier.semantics { heading() }, style = Zk.type.title, color = c.t1, maxLines = 2)
        }
    }
}

@Composable
private fun PageIcon(project: Project?, compact: Boolean) {
    val size = if (compact) 18.dp else 24.dp
    if (project == null) ZkIcon(ZkIcons.Kanban, tint = Zk.colors.t1, size = size) else ZkProjectIcon(project, size = size, tint = Zk.colors.t1)
}
