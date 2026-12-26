package com.uesteibar.zirkular.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerCheckRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pulse.PulseTile
import com.uesteibar.zirkular.ui.pulse.ROWS_WITHOUT_SEARCH
import com.uesteibar.zirkular.ui.pulse.RowPicture
import com.uesteibar.zirkular.ui.pulse.SelectorChevron
import com.uesteibar.zirkular.ui.pulse.Tiles
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

val InboxEntry.issueKeyOf: String
    get() = when (this) {
        is InboxEntry.One -> request.issueKey
        is InboxEntry.Group -> issueKey
    }

/** What a page's list needs to know about its project filter. */
data class PageScope(
    val name: String,
    val filtered: Boolean,
    val hidden: Int,
    /** A filtered page may still be filling from the replica: it must not call itself empty. */
    val mayBeFilling: Boolean,
    val onShowAll: () -> Unit,
)

/**
 * The title switcher: the tiles and the name of the current scope under the page title, which opens the project list.
 * It looks like a selector of Pulse, at the size of the text around it.
 *
 * @param tiles the projects to picture, [open] while the list is.
 */
@Composable
fun ScopeSwitcher(
    name: String,
    filtered: Boolean,
    tiles: List<String>,
    replica: Replica,
    open: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val tint = if (filtered) c.t1 else c.t3
    val behind = if (filtered) c.sel else c.bg
    val style = Zk.type.body.copy(fontWeight = FontWeight.Medium)
    val em = with(LocalDensity.current) { style.fontSize.toDp() }
    Row(
        modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(behind)
            .clickable(role = Role.Button, onClickLabel = "Choose projects", onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tiles.isNotEmpty()) {
            Tiles(PulseSlot.PROJECTS, tiles, answer = null, replica, em, behind)
            Spacer(Modifier.width(6.dp))
        }
        ZkText(name, Modifier.weight(1f, fill = false), style = style, color = tint, maxLines = 1)
        Spacer(Modifier.width(3.dp))
        SelectorChevron(open, tint, em)
    }
}

/** The rows of the list while it is open, which new counts do not move. */
private class HeldProjects {
    private var rows = emptyList<OfferedProject>()

    fun with(now: List<OfferedProject>): List<OfferedProject> = heldOrder(rows, now).also { rows = it }
}

/**
 * The project list, as Pulse's: "All projects" with the total, checked while none is picked, then each project with
 * what waits in it and a checkbox. Picking a project keeps it open; "All projects" clears and closes; so do Back and a
 * tap outside.
 *
 * @param opening a new one for each time it opens: the rows start in the order of then.
 */
@Composable
fun ScopePickerCard(
    visible: Boolean,
    opening: Int,
    page: ScopePage,
    replica: Replica,
    total: Int,
    offered: List<OfferedProject>,
    picked: Set<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val held = remember(opening) { HeldProjects() }
    val rows = held.with(offered)
    var query by rememberSheetQuery(visible)
    val wanted = query.trim()
    ZkPickerCard(
        visible = visible,
        title = "Projects",
        onDismiss = onDismiss,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = "Filter by name",
        autoFocus = false,
        searchable = rows.size > ROWS_WITHOUT_SEARCH,
    ) {
        if (wanted.isEmpty()) {
            item(key = "all") {
                ZkPickerCheckRow(
                    label = ALL_PROJECTS_LABEL,
                    checked = picked.isEmpty(),
                    onClick = {
                        onAll()
                        onDismiss()
                    },
                    detail = waitingLine(total, page),
                    leadingSize = RowPicture,
                ) { ZkIcon(ZkIcons.Kanban, tint = Zk.colors.t2) }
            }
        }
        items(rows.filter { replica.projects[it.id]?.name.orEmpty().contains(wanted, ignoreCase = true) }, key = { it.id }) { o ->
            ZkPickerCheckRow(
                label = replica.projects[o.id]?.name.orEmpty(),
                checked = o.id in picked,
                onClick = { onToggle(o.id) },
                detail = waitingLine(o.count, page),
                leadingSize = RowPicture,
            ) { PulseTile(PulseSlot.PROJECTS, o.id, answer = null, replica, RowPicture) }
        }
    }
}

/** The ids of the projects in the order of the sidebar. */
fun scopeOrder(replica: Replica, meId: String): List<String> = projectsPersonalFirst(replica, meId).map { it.id }

/** The line at the end of a filtered list that leaves things out. */
@Composable
fun HiddenNote(scope: PageScope) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText("${scope.hidden} in other projects · ", style = Zk.type.secondary, color = c.t4)
        Box(
            Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = scope.onShowAll),
            contentAlignment = Alignment.Center,
        ) {
            ZkText("Show all", style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = c.t2)
        }
    }
}
