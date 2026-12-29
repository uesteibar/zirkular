package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.ui.issue.ISSUE_LINK_HOST
import com.uesteibar.zirkular.ui.issue.REQUEST_LINK_HOST
import java.net.URI
import java.net.URLEncoder

/** The host of `zirkular://w/<slug>/…`: a link that says which workspace its page is in. */
const val WORKSPACE_LINK_HOST = "w"

private const val PROJECT_LINK_HOST = "project"

/** Between a project and the id of one of its views. */
private const val VIEW_LINK_STEP = "view"

/** What an [AppLink] opens. */
sealed interface LinkTarget {
    data class Issue(val key: String) : LinkTarget
    data class Request(val id: String) : LinkTarget
    data class Project(val id: String) : LinkTarget
    data class View(val project: String, val id: String) : LinkTarget
    data class Screen(val screen: ShellLink) : LinkTarget

    /** The workspace itself, on the tab the reader is on. */
    data object Workspace : LinkTarget

    /** Where a link into a workspace the reader is not in ends up: a sentence, and nothing opens. */
    data class NotAMember(val slug: String) : LinkTarget
}

/**
 * A link into the signed-in app: `zirkular://issue/KEY`, `request/ID`, `project/ID`, `project/ID/view/ID` and the [ShellLink] screens in
 * the open workspace ([workspace] is null), and `zirkular://w/<slug>/…` with the same pages in the
 * workspace it names. Notifications and the app icon's shortcuts use the second kind.
 */
data class AppLink(val workspace: String?, val target: LinkTarget) {
    val text: String
        get() {
            val page = when (target) {
                is LinkTarget.Issue -> listOf(ISSUE_LINK_HOST, target.key)
                is LinkTarget.Request -> listOf(REQUEST_LINK_HOST, target.id)
                is LinkTarget.Project -> listOf(PROJECT_LINK_HOST, target.id)
                is LinkTarget.View -> listOf(PROJECT_LINK_HOST, target.project, VIEW_LINK_STEP, target.id)
                is LinkTarget.Screen -> listOf(target.screen.host)
                is LinkTarget.NotAMember, LinkTarget.Workspace -> emptyList()
            }
            val place = workspace?.let { listOf(WORKSPACE_LINK_HOST, it) }.orEmpty()
            return "$APP_LINK_SCHEME://" + (place + page).joinToString("/", transform = ::encoded)
        }

    companion object {
        /** The link, or null for a text that is no page of the app: a pairing link, or something else. */
        fun parse(text: String): AppLink? {
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (uri.scheme != APP_LINK_SCHEME) return null
            val path = uri.rawPath.orEmpty().removePrefix("/")
            val steps = listOf(uri.host ?: return null) + if (path.isEmpty()) emptyList() else path.split("/").map(::decoded)
            if (steps.first() != WORKSPACE_LINK_HOST) return target(steps)?.let { AppLink(null, it) }
            val slug = steps.getOrNull(1)?.ifEmpty { null } ?: return null
            val page = steps.drop(2)
            return (if (page.isEmpty()) LinkTarget.Workspace else target(page))?.let { AppLink(slug, it) }
        }

        private fun target(steps: List<String>): LinkTarget? {
            val name = steps.first()
            return when (steps.size) {
                1 -> ShellLink.ofHost(name)?.let { LinkTarget.Screen(it) }
                2 -> steps[1].ifEmpty { null }?.let { item ->
                    when (name) {
                        ISSUE_LINK_HOST -> LinkTarget.Issue(item)
                        REQUEST_LINK_HOST -> LinkTarget.Request(item)
                        PROJECT_LINK_HOST -> LinkTarget.Project(item)
                        else -> null
                    }
                }
                4 -> LinkTarget.View(steps[1], steps[3]).takeIf {
                    name == PROJECT_LINK_HOST && steps[2] == VIEW_LINK_STEP && it.project.isNotEmpty() && it.id.isNotEmpty()
                }
                else -> null
            }
        }

        private fun decoded(step: String): String = runCatching { URI("/$step").path.drop(1) }.getOrDefault(step)

        private fun encoded(step: String): String = URLEncoder.encode(step, Charsets.UTF_8.name()).replace("+", "%20")
    }
}
