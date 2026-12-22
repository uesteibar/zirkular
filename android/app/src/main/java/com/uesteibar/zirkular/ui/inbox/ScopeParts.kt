package com.uesteibar.zirkular.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.components.projectIconOf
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

private val CHECK_SIZE = 18.dp

/** The title switcher: the current scope under the page title, which opens the project list. */
@Composable
fun ScopeSwitcher(name: String, filtered: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Zk.colors
    val tint = if (filtered) c.t1 else c.t3
    Row(
        modifier
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (filtered) c.sel else c.bg)
            .clickable(role = Role.Button, onClickLabel = "Choose projects", onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ZkText(name, Modifier.weight(1f, fill = false), style = Zk.type.body.copy(fontWeight = FontWeight.Medium), color = tint, maxLines = 1)
        ZkIcon(ZkIcons.ChevronDown, tint = tint, size = 16.dp)
    }
}

/**
 * The project list: "All projects" with the total, then each offered project with its count and a
 * checkbox. Picking a project keeps it open; "All projects" clears and closes; so do Back and a tap outside.
 */
@Composable
fun ScopePickerCard(
    visible: Boolean,
    replica: Replica,
    total: Int,
    offered: List<OfferedProject>,
    picked: Set<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    ZkPickerCard(
        visible = visible,
        title = "Projects",
        onDismiss = onDismiss,
        query = "",
        onQueryChange = {},
        searchable = false,
    ) {
        item(key = "all") {
            ScopeRow(ALL_PROJECTS_LABEL, total, checked = null, icon = { ZkIcon(ZkIcons.Kanban, tint = Zk.colors.t2) }) {
                onAll()
                onDismiss()
            }
        }
        items(offered, key = { it.id }) { o ->
            val project = replica.projects[o.id]
            ScopeRow(
                label = project?.name.orEmpty(),
                count = o.count,
                checked = o.id in picked,
                icon = { ZkIcon(projectIconOf(project), tint = Zk.colors.t2) },
                onClick = { onToggle(o.id) },
            )
        }
    }
}

/** The ids of the projects in the order of the sidebar. */
fun scopeOrder(replica: Replica, meId: String): List<String> = projectsPersonalFirst(replica, meId).map { it.id }

/** [checked] is null for the row that is not a choice among others. */
@Composable
private fun ScopeRow(label: String, count: Int, checked: Boolean?, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .height(ZkDimens.pickerRow)
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (checked == null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.toggleable(checked, role = Role.Checkbox) { onClick() },
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(12.dp))
        ZkText(label, Modifier.weight(1f), maxLines = 1)
        ZkText("$count", style = Zk.type.secondary, color = c.t4)
        Spacer(Modifier.width(12.dp))
        if (checked == null) {
            Spacer(Modifier.size(CHECK_SIZE))
        } else {
            val shape = RoundedCornerShape(5.dp)
            Box(
                Modifier
                    .size(CHECK_SIZE)
                    .clip(shape)
                    .background(if (checked) c.ink else c.sheet)
                    .border(1.5.dp, if (checked) c.ink else c.t4, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) ZkIcon(ZkIcons.Check, tint = c.bg, size = 14.dp)
            }
        }
    }
}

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
