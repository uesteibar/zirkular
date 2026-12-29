package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.issuesHeld
import com.uesteibar.zirkular.ui.daily.DailyActionOverlays
import com.uesteibar.zirkular.ui.daily.rememberDailyActionController
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.daily.rememberToday
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.projects.ProjectManagementOverlays
import com.uesteibar.zirkular.ui.projects.ProjectManagementState
import com.uesteibar.zirkular.ui.projects.ProjectMissing
import com.uesteibar.zirkular.ui.projects.rememberProjectManagementState
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.views.FilterMenu
import com.uesteibar.zirkular.ui.views.FilterMenuState
import com.uesteibar.zirkular.ui.views.PageOf
import com.uesteibar.zirkular.ui.views.ViewForm
import com.uesteibar.zirkular.ui.views.ViewFormCard
import com.uesteibar.zirkular.ui.views.ViewFormEvents
import com.uesteibar.zirkular.ui.views.ViewFormFacts
import com.uesteibar.zirkular.ui.views.ViewMenuAction
import com.uesteibar.zirkular.ui.views.pageOf
import com.uesteibar.zirkular.ui.views.rememberFilterMenu
import com.uesteibar.zirkular.ui.views.restoredForm
import com.uesteibar.zirkular.ui.views.savedForm
import com.uesteibar.zirkular.ui.views.without
import java.time.LocalDate
import kotlinx.coroutines.launch

private const val VIEW_GONE = "This view was deleted"

/** The open form as it outlives the process. A closed one leaves nothing to come back. */
private val FormSaver: Saver<MutableState<ViewForm?>, String> =
    Saver(save = { savedForm(it.value) }, restore = { mutableStateOf(restoredForm(it)) })

/**
 * The issues of a project, `project/{id}`, or of all of them, `project/all`; of one of its saved views with [viewId],
 * `project/{id}/view/{viewId}`. They come as a list, a board or day by day, with the filters and the display of the
 * open view or of this phone. The page also makes, changes and deletes the views.
 */
@Composable
fun ProjectScreen(projectId: String, viewId: String?, tools: ProjectTools, nav: ProjectNav, hold: RowHold) {
    val state by tools.replica.state.collectAsStateWithLifecycle()
    val today = rememberToday { prev, curr -> tools.ui.onTodayRolledOver(prev, curr) }
    // Up here, so that what is typed waits for the replica to come back after the app was killed.
    var form by rememberSaveable(saver = FormSaver) { mutableStateOf(null) }
    val filterMenu = rememberFilterMenu()
    val mgmt = rememberProjectManagementState()
    val listState = rememberSaveable(projectId, viewId, saver = LazyListState.Saver) { LazyListState() }

    val at = if (projectId == ALL_SCOPE && state.ready) PageOf.Shown(null) else pageOf(state.view, projectId, viewId, state.caughtUp)
    LaunchedEffect(at) {
        if (at == PageOf.ViewGone && nav.isHere()) {
            nav.view(null)
            tools.toasts.show(VIEW_GONE)
        }
    }
    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        if (at !is PageOf.Shown) {
            val scope = rememberCoroutineScope()
            ProjectMissing(at == PageOf.ProjectGone, state, onRetry = { scope.launch { tools.replica.catchUp() } }, onBack = nav.back)
            return@Box
        }
        val page = rememberProjectPage(state, tools, state.view.projects[projectId], at.view, form, rememberNow())
        OpenFormAsked(page) { form = it }
        val events = viewEvents(page, tools, nav) { form = it }
        PageContent(page, tools, nav, mgmt, hold, today, listState, filterMenu, events)
        ViewFormOver(page, tools, nav, form, { form = it }, filterMenu)
        if (page.project != null) {
            ProjectManagementOverlays(
                state = mgmt,
                replica = state.view,
                credentials = tools.replica.activeSession()?.credentials,
                writeRefusedReason = state.writeRefusedReason,
                actions = tools.actions,
                onProjectDeleted = { nav.projectDeleted() },
                onEpicCreated = { nav.epic(it.id) },
            )
        }
    }
}

@Composable
private fun PageContent(
    page: ProjectPage,
    tools: ProjectTools,
    nav: ProjectNav,
    mgmt: ProjectManagementState,
    hold: RowHold,
    today: LocalDate,
    listState: LazyListState,
    filterMenu: FilterMenuState,
    events: ViewPageEvents,
) {
    val daily = rememberDailyActionController(tools.replica, tools.writes, tools.toasts.asToaster(), tools.ui, tools.writeScope)
    val rows = IssueRows(
        marks = remember(page.replica, page.me) { IssueMarksIndex.build(page.replica, page.me) },
        nowMs = rememberNowMs(),
        today = today,
        daily = daily,
        hold = hold,
        epicLaneEnd = epicLaneEnd(page, tools, nav, mgmt).takeIf { !page.onAll },
    )
    val top = rememberProjectTopBar(page, nav, mgmt, today, events)
    ProjectIssues(page, tools, nav, rows, top, listState) { ViewPills(page, filterMenu, tools, nav, events) }
    if (page.settings.display.layout == ProjectLayout.Daily) {
        DailyActionOverlays(daily, page.replica, today, page.state.writeRefusedReason)
    }
}

/** "Edit view" on a pill that is not open opens that view first: its page then opens the form. */
@Composable
private fun OpenFormAsked(page: ProjectPage, onForm: (ViewForm) -> Unit) {
    val asked = page.saved?.takeIf { it.id == page.ui.viewToEdit } ?: return
    LaunchedEffect(asked.id) {
        page.ui.viewToEdit = null
        onForm(ViewForm.edit(asked, page.ui.views.of(asked)))
    }
}

private fun viewEvents(page: ProjectPage, tools: ProjectTools, nav: ProjectNav, onForm: (ViewForm) -> Unit) = ViewPageEvents(
    onNew = { onForm(ViewForm.new(page.settings.filters, page.settings.display.toView())) },
    onMenu = { view, action -> onViewMenu(page, view, action, tools, nav, onForm) },
)

private fun onViewMenu(page: ProjectPage, view: SavedView, action: ViewMenuAction, tools: ProjectTools, nav: ProjectNav, onForm: (ViewForm) -> Unit) {
    val isOpen = view.id == page.saved?.id
    when (action) {
        ViewMenuAction.Edit -> if (isOpen) {
            onForm(ViewForm.edit(view, page.ui.views.of(view)))
        } else {
            page.ui.viewToEdit = view.id
            nav.view(view.id)
        }
        ViewMenuAction.Duplicate -> tools.views.duplicate(view) { nav.view(it.id) }
        ViewMenuAction.CopyLink -> tools.copyLink(view)
        ViewMenuAction.MoveLeft -> tools.views.move(view, -1)
        ViewMenuAction.MoveRight -> tools.views.move(view, 1)
        ViewMenuAction.Delete -> tools.views.delete(
            view,
            onLeave = { if (isOpen) nav.view(null) },
            onBack = { if (isOpen) nav.view(it.id) },
        )
    }
}

/** The form of a view when it is open, and the filter menu, which is the page's or the form's. */
@Composable
private fun ViewFormOver(
    page: ProjectPage,
    tools: ProjectTools,
    nav: ProjectNav,
    form: ViewForm?,
    onForm: (ViewForm?) -> Unit,
    filterMenu: FilterMenuState,
) {
    val name = remember { FocusRequester() }
    val sender = remember { FormSender() }
    val under = page.saved ?: ViewForm.blank(page.projectScope)
    val change = { edit: (ViewForm) -> ViewForm? -> if (form != null) onForm(edit(form)) }
    val events = ViewFormEvents(
        onName = { typed ->
            sender.error = null
            change { it.named(typed) }
        },
        onAddFilter = filterMenu::openFields,
        onOpenValues = filterMenu::openValues,
        onRemove = { gone -> change { it.filtered(under) { filters -> filters.without(gone.field) } } },
        onSave = { if (form != null && page.canWrite) sender.save(form, page, tools, nav, onForm) },
        onCancel = {
            sender.forget()
            onForm(null)
        },
    )
    if (page.project != null) ViewFormCard(form, formFacts(page, sender), name, events)
    FilterMenu(
        state = filterMenu,
        replica = page.replica,
        projectId = page.projectId,
        filters = page.settings.filters,
        onFilter = { edit -> if (form == null) page.settings.filter(edit) else change { it.filtered(under, edit) } },
        takesKeyboard = form != null,
        onClose = { if (form != null) runCatching { name.requestFocus() } },
    )
}

@Composable
private fun formFacts(page: ProjectPage, sender: FormSender): ViewFormFacts {
    val filters = page.settings.filters
    val display = page.settings.display
    val links = page.replica.links
    return ViewFormFacts(
        replica = page.replica,
        filters = filters,
        issueCount = remember(page.everyIssue, links, filters, display, page.now) {
            issuesHeld(page.everyIssue, links, filters, display.toView(), page.me, page.now).size
        },
        refused = page.state.writeRefusedReason,
        error = sender.error,
        busy = sender.sending != null,
    )
}

/** Saves the form, and knows whether it is on its way or what the server had against it. */
private class FormSender {
    var error by mutableStateOf<String?>(null)
    var sending by mutableStateOf<ViewForm?>(null)
        private set

    fun forget() {
        error = null
        sending = null
    }

    fun save(form: ViewForm, page: ProjectPage, tools: ProjectTools, nav: ProjectNav, onForm: (ViewForm?) -> Unit) {
        val project = page.project
        if (project == null || !form.isReady || sending != null) return
        val saved = page.saved
        val out = if (form.viewId == null) form.sending() else form
        error = null
        sending = out
        onForm(out)
        // Canceled while it was on its way: it is saved all the same, and nobody waits for it here.
        val ifWaiting = { next: () -> Unit ->
            if (sending === out) {
                forget()
                next()
            }
        }
        val close = {
            onForm(null)
            // What the form was opened over is in the view now.
            if (saved != null) page.ui.views.reset(saved.id) else page.ui.setFilters(page.projectScope, emptyList())
        }
        val onRefused = { why: String -> ifWaiting { error = why } }
        if (form.viewId != null && saved != null) {
            tools.views.saveForm(saved, out, onSaved = { ifWaiting(close) }, onRefused)
        } else {
            val onCreated = { made: SavedView ->
                ifWaiting {
                    close()
                    nav.view(made.id)
                }
            }
            tools.views.create(project.id, out, onCreated, onRefused)
        }
    }
}
