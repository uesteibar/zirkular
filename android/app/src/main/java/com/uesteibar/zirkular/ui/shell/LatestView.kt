package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.inbox.LinkedRequest
import com.uesteibar.zirkular.ui.inbox.linkedRequest
import com.uesteibar.zirkular.ui.issue.ISSUE_ROUTE_PATTERN
import com.uesteibar.zirkular.ui.lists.ALL_SCOPE
import com.uesteibar.zirkular.ui.recurring.RECURRING_LIST_ROUTE
import com.uesteibar.zirkular.ui.recurring.RECURRING_ROUTE
import com.uesteibar.zirkular.ui.workspaces.WORKSPACE_SETTINGS_ROUTE
import java.net.URLEncoder
import kotlinx.serialization.Serializable

private const val REQUEST_PAGE = "request/{id}"
internal const val PROJECT_PAGE = "project/{id}"
internal const val VIEW_PAGE = "project/{id}/view/{viewId}"
internal const val EPICS_PAGE = "project/{id}/epics"

/** Addresses from before epics lost their pages: they lead on to where an epic and the epics are now. */
internal const val EPIC_PAGE = "project/{id}/epic/{epicId}"
internal const val ARCHIVED_PAGE = "project/{id}/archived"
private const val MEMBER_PAGE = "member/{id}"

/** The pages that are remembered over a tab, each with the arguments its route takes. */
private val PAGES: Map<String, List<String>> = mapOf(
    ISSUE_ROUTE_PATTERN to listOf("key"),
    REQUEST_PAGE to listOf("id"),
    PROJECT_PAGE to listOf("id"),
    VIEW_PAGE to listOf("id", "viewId"),
    EPICS_PAGE to listOf("id"),
    EPIC_PAGE to listOf("id", "epicId"),
    ARCHIVED_PAGE to listOf("id"),
    RECURRING_LIST_ROUTE to listOf("id"),
    RECURRING_ROUTE to listOf("id", "recurrenceId"),
    MEMBER_PAGE to listOf("id"),
    WORKSPACE_SETTINGS_ROUTE to emptyList(),
)

/** What a workspace was on last: a place of the pill or its menu, and the one page on top of it. */
@Serializable
data class LatestView(
    val place: String,
    val page: String? = null,
    val args: Map<String, String> = emptyMap(),
    /** On the Inbox: its Mentions side. */
    val mentions: Boolean = false,
) {
    val root: Place get() = Place.of(place) ?: Place.start

    /** The route of [page] with its arguments in. */
    val route: String?
        get() = page?.let {
            args.entries.fold(it) { route, (name, value) -> route.replace("{$name}", URLEncoder.encode(value, "UTF-8")) }
        }
}

/**
 * The view to remember with the page [route] on top of [root]. Null for what is not remembered:
 * search, the pages that connect or invite, debug pages and sheets.
 */
fun latestViewOf(root: Place, route: String?, argument: (String) -> String?, mentions: Boolean): LatestView? {
    Place.of(route)?.let { at ->
        return LatestView(at.route, mentions = mentions && at == Place.Inbox).takeIf { at.staysOnSwitch }
    }
    val names = PAGES[route] ?: return null
    val args = names.associateWith { argument(it) ?: return null }
    return LatestView(root.route, route, args, mentions && root == Place.Inbox)
}

/** The list to show in place of this view's page when what it names is not in the replica. Null when it is there. */
fun LatestView.listInstead(replica: Replica, me: String): Place? {
    val id = args["id"]
    val project = id == ALL_SCOPE || id in replica.projects
    return when (page) {
        ISSUE_ROUTE_PATTERN -> Place.MyIssues.takeIf { args["key"] !in replica.issues }
        REQUEST_PAGE -> Place.Inbox.takeIf {
            linkedRequest(id.orEmpty(), replica.requests, me, caughtUp = true) == LinkedRequest.Missing
        }
        // The project's page takes a gone view to All issues itself.
        PROJECT_PAGE, VIEW_PAGE, EPICS_PAGE, ARCHIVED_PAGE, RECURRING_LIST_ROUTE -> Place.Projects.takeIf { !project }
        EPIC_PAGE -> Place.Projects.takeIf { !project || args["epicId"] !in replica.epics }
        RECURRING_ROUTE -> Place.Projects.takeIf { !project || replica.recurrences[args["recurrenceId"]]?.projectId != id }
        MEMBER_PAGE -> Place.Members.takeIf { replica.members[id].let { it == null || it.revokedAt != null } }
        else -> null
    }
}
