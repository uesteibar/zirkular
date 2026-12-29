package com.uesteibar.zirkular.ui.views

import com.uesteibar.zirkular.api.ViewPatch
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.SavedView
import com.uesteibar.zirkular.replica.VIEW_NAME_MAX
import com.uesteibar.zirkular.replica.ViewDisplay
import com.uesteibar.zirkular.replica.ViewDisplayPatch
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.ui.drafts.SentAs
import com.uesteibar.zirkular.ui.drafts.sendAs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable

/**
 * The open form of a view: a new one, or the one named by [viewId]. The list behind it shows what it has, and none
 * of it is anywhere else, so closing it puts everything back.
 */
@Serializable
data class ViewForm(
    val viewId: String?,
    val name: String,
    /** The name when the form opened: what is not touched is not sent. */
    val openedAs: String,
    val change: ViewChange,
    val sent: SentAs? = null,
) {
    val isReady: Boolean get() = name.isNotBlank()

    fun named(name: String): ViewForm = copy(name = name.take(VIEW_NAME_MAX))

    fun over(view: SavedView): SavedView = change.over(view)

    fun filtered(view: SavedView, change: (List<ViewFilter>) -> List<ViewFilter>): ViewForm =
        copy(change = if (viewId == null) this.change.copy(filters = change(over(view).filters)) else this.change.filtered(view, change))

    /** What saving [view] sends. */
    fun patch(view: SavedView): ViewPatch =
        change.against(view).toPatch().copy(name = name.trim().takeIf { it != openedAs && it != view.name })

    /** The form as it goes out as a new view: the same content sent again keeps its key (law 40). */
    fun sending(): ViewForm = copy(sent = sendAs(sent, listOf(name.trim(), ZkJson.encodeToString(ViewChange.serializer(), change))))

    companion object {
        fun new(filters: List<ViewFilter>, display: ViewDisplay): ViewForm = ViewForm(
            viewId = null,
            name = "",
            openedAs = "",
            change = ViewChange(
                filters,
                ViewDisplayPatch(display.layout, display.group, display.dailyGroup, display.done, display.canceled, display.subIssues),
            ),
        )

        fun edit(view: SavedView, change: ViewChange): ViewForm = ViewForm(view.id, view.name, view.name, change)

        /** What a new view is a change to. */
        fun blank(projectId: String): SavedView = SavedView(id = "", projectId = projectId, name = "")
    }
}

/** An open form as the system keeps it while the app is away; null when none is open. */
fun savedForm(form: ViewForm?): String? = form?.let { ZkJson.encodeToString(ViewForm.serializer(), it) }

/** Null for what another version of the app kept in another shape. */
fun restoredForm(saved: String): ViewForm? = try {
    ZkJson.decodeFromString(ViewForm.serializer(), saved)
} catch (_: SerializationException) {
    null
}
