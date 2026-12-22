package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSegmentedTabs
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import com.uesteibar.zirkular.ui.theme.ZkDimens

/**
 * How the app says that something waits in another workspace. Both are built so that people can
 * try them (ZIR-189): the one that is not picked goes, and this choice with it.
 */
enum class WorkspaceIndicator(val wire: String, val label: String) {
    /** The number of the others on the pill ([WaitingCount]). */
    Count("count", "Count"),

    /** A dot on the pill ([WaitingDot]), and a line in the Inbox that names them ([AlsoNewLine]). */
    Line("line", "Line"),
    ;

    companion object {
        fun of(wire: String?): WorkspaceIndicator = entries.firstOrNull { it.wire == wire } ?: Count
    }
}

/** The side of the Inbox to open for what is new there: the one on screen when it has some, else the other. */
fun newsSegment(waiting: WorkspaceWaiting, onScreen: InboxSegment): InboxSegment = when {
    onScreen == InboxSegment.Decisions && waiting.pending > 0 -> InboxSegment.Decisions
    waiting.unread > 0 -> InboxSegment.Mentions
    else -> InboxSegment.Decisions
}

/** On the Profile: which of the two this phone shows. */
@Composable
fun WorkspaceIndicatorSection(picked: WorkspaceIndicator, onPick: (WorkspaceIndicator) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        ZkSectionHeader("Workspace indicator")
        ZkSegmentedTabs(
            tabs = WorkspaceIndicator.entries.map { it.label },
            selected = picked.ordinal,
            onSelect = { onPick(WorkspaceIndicator.entries[it]) },
            modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp),
        )
    }
}
