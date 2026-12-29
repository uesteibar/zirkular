package com.uesteibar.zirkular.ui.shell

import androidx.compose.ui.graphics.vector.ImageVector
import com.uesteibar.zirkular.debug.SyncDebug
import com.uesteibar.zirkular.gallery.Gallery
import com.uesteibar.zirkular.ui.icons.ZkIcons

/**
 * The ZIR-78 sub-issue that builds each surface, in the order the epic lists them. One place to
 * correct if the numbers move.
 */
object Slices {
    const val LISTS = "ZIR-84"
    const val INBOX = "ZIR-87"
    const val MEMBERS = "ZIR-88"
    const val PROJECTS = "ZIR-89"
}

/** Where the pill and its menu go. */
enum class Place(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val slot: Slot,
    val filledBy: String?,
    val about: String,
) {
    Inbox("inbox", "Inbox", ZkIcons.Inbox, Slot.Tab, null, "Updates on the issues you follow, read and unread, with archive and Undo."),
    Pulse("pulse", "Pulse", ZkIcons.Activity, Slot.Tab, null, "What happened in this workspace, said in sentences."),
    MyIssues("my", "My issues", ZkIcons.UserRound, Slot.Tab, null, "The issues assigned to you, grouped by status."),
    Projects("projects", "Projects", ZkIcons.Box, Slot.Tab, null, "Every project with its epics and issues."),
    Search("search", "Search", ZkIcons.Search, Slot.Search, null, "Find issues by title, key or text, and jump to projects and people."),
    GetStarted("get-started", "Get started", ZkIcons.ListChecks, Slot.Menu, null, "The first steps of a new workspace."),
    Members("members", "Members", ZkIcons.Users, Slot.Menu, null, "The humans and agents in this workspace."),
    ConnectAgent("connect-agent", "Connect an agent", ZkIcons.Plug, Slot.Menu, null, "A one-time code an agent trades for its token."),
    InviteHuman("invite", "Invite a human", ZkIcons.Plus, Slot.Menu, null, "An invite link for a new human member."),
    Profile("profile", "Profile", ZkIcons.UserRound, Slot.Menu, null, "Your name, picture and devices."),
    Components("components", "Components", ZkIcons.LayoutGrid, Slot.Menu, null, "Every shared component, in light and dark."),
    SyncDebugPage("sync-debug", "Sync debug", ZkIcons.Activity, Slot.Menu, null, "Replica counts, stream state, cache and write probes."),
    ;

    enum class Slot { Tab, Search, Menu }

    /** Whether a switch of workspace stays on this page. */
    val staysOnSwitch: Boolean get() = slot == Slot.Tab || this == Members || this == Profile

    /** Debug-only pages exist in debug builds only. */
    val available: Boolean
        get() = when (this) {
            Components -> Gallery.AVAILABLE
            SyncDebugPage -> SyncDebug.AVAILABLE
            else -> true
        }

    companion object {
        val start = Inbox
        val tabs = entries.filter { it.slot == Slot.Tab }
        fun of(route: String?): Place? = entries.firstOrNull { it.route == route }

        /** The place that the page at [route] belongs to. Null for a page that opens from any of them. */
        fun under(route: String?): Place? = of(route) ?: when {
            route?.startsWith("member/") == true -> Members
            route?.startsWith("project/") == true -> Projects
            else -> null
        }
    }
}
