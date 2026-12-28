package com.uesteibar.zirkular.ui.views

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.ViewPatch
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewDisplayPatch
import com.uesteibar.zirkular.replica.ViewFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.Serializable

/** What you changed in a view and did not save: only what you touched, so that the rest follows the server. */
@Serializable
data class ViewChange(val filters: List<ViewFilter>? = null, val display: ViewDisplayPatch = ViewDisplayPatch()) {
    val isEmpty: Boolean get() = filters == null && display == ViewDisplayPatch()

    fun over(view: SavedView): SavedView = view.copy(filters = filters ?: view.filters, display = display.over(view.display))

    /** This change with [other] under it: what this one touched wins. */
    fun onTopOf(other: ViewChange): ViewChange = ViewChange(
        filters = filters ?: other.filters,
        display = ViewDisplayPatch(
            layout = display.layout ?: other.display.layout,
            group = display.group ?: other.display.group,
            dailyGroup = display.dailyGroup ?: other.display.dailyGroup,
            done = display.done ?: other.display.done,
            canceled = display.canceled ?: other.display.canceled,
            subIssues = display.subIssues ?: other.display.subIssues,
        ),
    )

    /** Without what [view] says already. */
    fun against(view: SavedView): ViewChange = ViewChange(
        filters = filters?.takeUnless { sameFilters(it, view.filters) },
        display = differing(view.display, display.over(view.display)),
    )

    fun filtered(view: SavedView, change: (List<ViewFilter>) -> List<ViewFilter>): ViewChange =
        copy(filters = change(over(view).filters)).against(view)

    fun shown(view: SavedView, change: (ViewDisplay) -> ViewDisplay): ViewChange {
        val now = over(view).display
        return ViewChange(display = differing(now, change(now))).onTopOf(this).against(view)
    }

    fun toPatch(): ViewPatch = ViewPatch(filters = filters, display = display.takeIf { it != ViewDisplayPatch() })
}

private fun differing(from: ViewDisplay, to: ViewDisplay): ViewDisplayPatch = ViewDisplayPatch(
    layout = to.layout.takeIf { it != from.layout },
    group = to.group.takeIf { it != from.group },
    dailyGroup = to.dailyGroup.takeIf { it != from.dailyGroup },
    done = to.done.takeIf { it != from.done },
    canceled = to.canceled.takeIf { it != from.canceled },
    subIssues = to.subIssues.takeIf { it != from.subIssues },
)

/** Filters and their values have an order only to be read in: the same ones in another order hold the same issues. */
private fun sameFilters(a: List<ViewFilter>, b: List<ViewFilter>): Boolean {
    fun asSet(filters: List<ViewFilter>) = filters.mapTo(HashSet()) { Triple(it.field, it.op, it.values.toSet()) }
    return a.size == b.size && asSet(a) == asSet(b)
}

/** The unsaved changes to each view: in memory only, so an app restart drops them. */
@Stable
class ViewChanges {
    private var byView by mutableStateOf<Map<String, ViewChange>>(emptyMap())

    fun of(view: SavedView): ViewChange = byView[view.id]?.against(view) ?: ViewChange()

    fun isChanged(view: SavedView): Boolean = !of(view).isEmpty

    /** The view as you see it: the server's, under your change. */
    fun shown(view: SavedView): SavedView = of(view).over(view)

    fun filter(view: SavedView, change: (List<ViewFilter>) -> List<ViewFilter>) = put(view.id, of(view).filtered(view, change))

    fun show(view: SavedView, change: (ViewDisplay) -> ViewDisplay) = put(view.id, of(view).shown(view, change))

    fun reset(id: String) = put(id, ViewChange())

    /** Takes the change of [view] away, to send it. */
    fun take(view: SavedView): ViewChange = of(view).also { reset(view.id) }

    /** A change that did not go comes back, under what was changed since. */
    fun putBack(view: SavedView, change: ViewChange) = put(view.id, of(view).onTopOf(change).against(view))

    /** Drops what the server came to say too, for good: a later change there shows. */
    fun settle(views: Map<String, SavedView>) {
        val next = byView.mapValues { (id, change) -> views[id]?.let(change::against) ?: change }.filterValues { !it.isEmpty }
        if (next != byView) byView = next
    }

    /**
     * Settles as [views] go by, for as long as it runs. It reads them as they are now, not as a page last drew them: a
     * save refused within one frame was drawn as saved, and would take the change that just came back with it.
     */
    suspend fun follow(views: Flow<Map<String, SavedView>>) = views.distinctUntilChanged().collect { settle(it) }

    private fun put(id: String, change: ViewChange) {
        byView = if (change.isEmpty) byView - id else byView + (id to change)
    }
}
