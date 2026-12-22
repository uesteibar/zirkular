package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Mention
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.inbox.DiffPiecesText
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val NO_CHANGES = "No changes"
private const val FOLDED = "⋯"
private val LINE_ICON = 14.dp

/** One thing that changed on the issue. */
@Composable
internal fun ChangeLine(item: ActivityItem.Line, ends: LineEnds, ctx: IssueContext, names: ChangeNames) {
    val change = item.change
    val actor = item.ev.actor
    val icon = when (change) {
        Change.Paused -> ZkIcons.Pause
        Change.Resumed -> ZkIcons.Play
        else -> null
    }
    // With an icon on the line, who did it shows their avatar in the sentence.
    val parts = remember(change, actor, names, icon) {
        val who = names.member(actor)
        listOf(if (icon == null) Part.Actor(actor, who) else Part.Person(actor, who), Part.Quiet(" ")) + changeParts(change, actor, names)
    }
    var showDiff by remember(item.ev.seq, item.ev.at) { mutableStateOf(false) }
    OnLine(ends, ActivityDimens.eventPad, marks = { if (icon == null) LineAvatar(actor, ctx) else LineIcon(icon) }) {
        if (change is Change.Description) {
            Column {
                SentenceText(
                    parts, item.ev.at, ctx,
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = if (showDiff) "Hide what changed" else "Show what changed") { showDiff = !showDiff }
                        .padding(vertical = ActivityDimens.eventPad),
                )
                if (showDiff) DescriptionDiff(change.from, change.to)
            }
        } else {
            SentenceText(parts, item.ev.at, ctx, Modifier.padding(vertical = ActivityDimens.eventPad))
        }
    }
}

/** Another issue mentioned this one: opens that issue. */
@Composable
internal fun MentionLine(mention: Mention, ends: LineEnds, ctx: IssueContext) {
    val title = ctx.r.issues[mention.from]?.title
    val who = ctx.name(mention.actor)
    val parts = remember(mention, title, who) {
        listOf(Part.Actor(mention.actor, who), Part.Quiet(" ")) + mentionParts(mention.from, title)
    }
    OnLine(ends, ActivityDimens.eventPad, marks = { LineIcon(ZkIcons.Link) }) {
        SentenceText(
            parts, mention.at, ctx,
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { ctx.nav.issue(mention.from) }
                .padding(vertical = ActivityDimens.eventPad),
        )
    }
}

/** An icon in the place of an avatar. */
@Composable
private fun LineIcon(icon: ImageVector) {
    ZkIcon(icon, Modifier.size(ActivityDimens.avatar), tint = Zk.colors.t3, size = LINE_ICON)
}

/** What one edit of the description changed, over its Markdown source. */
@Composable
private fun DescriptionDiff(from: String, to: String) {
    val c = Zk.colors
    // A big rewrite takes long to compare: not on the thread that draws.
    val computed by produceState<List<DiffRow>?>(null, from, to) { value = withContext(Dispatchers.Default) { editDiff(from, to) } }
    val rows = computed ?: return
    Column(Modifier.fillMaxWidth().padding(bottom = ActivityDimens.eventPad)) {
        if (rows.isEmpty()) ZkText(NO_CHANGES, style = Zk.type.secondary, color = c.t4)
        rows.forEach { row ->
            when (row) {
                DiffRow.Gap -> ZkText(FOLDED, Modifier.semantics { contentDescription = "Unchanged lines" }, style = Zk.type.secondary, color = c.t4)
                is DiffRow.Hunk -> DiffPiecesText(row.pieces, Zk.type.secondary)
            }
        }
    }
}
