package com.uesteibar.zirkular.shortcuts

import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget
import com.uesteibar.zirkular.ui.shell.ShellLink
import com.uesteibar.zirkular.ui.workspaces.workspaceInitial

/** Android's launchers show four rows: three, and [NEW_ISSUE_LABEL]. */
private const val MAX_WORKSPACES = 3
private const val NEW_ISSUE_ID = "new-issue"
private const val NEW_ISSUE_LABEL = "New issue"

/** A row of the list that a long press on the app icon opens. [id] is what a pinned one is known by. */
data class AppShortcut(val id: String, val label: String, val link: AppLink, val icon: ShortcutIcon)

sealed interface ShortcutIcon {
    /** A workspace's chip: its [picture], or its [initial] on the grey of its place [at] in the member's list. */
    data class Chip(val initial: String, val at: Int, val picture: String? = null) : ShortcutIcon
    data object Plus : ShortcutIcon
}

/** The workspaces, the open one first and then by last use, and a new issue in the open one. */
fun appShortcuts(session: StoredSession?): List<AppShortcut> {
    val open = session?.workspace ?: return emptyList()
    val newIssue = AppShortcut(
        id = NEW_ISSUE_ID,
        label = NEW_ISSUE_LABEL,
        link = AppLink(open.slug, LinkTarget.Screen(ShellLink.NewIssue)),
        icon = ShortcutIcon.Plus,
    )
    return session.byLastUse.take(MAX_WORKSPACES).map { shortcut(it, session.workspaces.indexOf(it)) } + newIssue
}

/** Its id is the workspace's own, so that a pinned one follows a new name or slug. */
private fun shortcut(workspace: Workspace, at: Int) = AppShortcut(
    id = workspace.id,
    label = workspace.name,
    link = AppLink(workspace.slug, LinkTarget.Workspace),
    icon = ShortcutIcon.Chip(workspaceInitial(workspace.name), at, workspace.avatarImage),
)
