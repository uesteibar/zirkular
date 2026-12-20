package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.pauseOffered
import com.uesteibar.zirkular.replica.parentOf
import com.uesteibar.zirkular.replica.waitingOn
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate

private const val MAX_LABELS_SHOWN = 2

/** The key over the title, as in Linear: grey, then big and bold. */
@Composable
fun IssueTitle(issue: Issue, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 4.dp, bottom = 12.dp)) {
        ZkText(issue.key, style = Zk.type.heading.copy(fontWeight = FontWeight.Normal), color = Zk.colors.t3)
        Spacer(Modifier.padding(top = 2.dp))
        ZkText(issue.title, style = Zk.type.title, maxLines = 6)
    }
}

/** The property chips in one quiet tray, a chip for each property whether it has a value or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PropertyPanel(issue: Issue, ctx: IssueContext, onOpen: (Property) -> Unit, modifier: Modifier = Modifier) {
    val r = ctx.r
    val c = Zk.colors
    val assignee = issue.assigneeId?.let { r.members[it] }
    val epic = issue.epicId?.let { r.epics[it] }
    val parent = parentOf(r, issue.key)
    val today = LocalDate.now()
    Box(modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.wash).padding(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val status = IssueStatus.entries.firstOrNull { it.wire == issue.status } ?: IssueStatus.Backlog
            ZkChip({ onOpen(Property.Status) }, label = STATUS_LABEL[issue.status] ?: issue.status, leading = { StatusGlyph(status, size = 16.dp) })
            ZkChip(
                { onOpen(Property.Assignee) },
                label = assignee?.short ?: "Assignee",
                placeholder = assignee == null,
                icon = if (assignee == null) ZkIcons.UserRound else null,
                leading = assignee?.let { { ZkAvatar(it.avatar, it.isAgent, size = 18.dp, image = it.avatarImage) } },
            )
            ZkChip({ onOpen(Property.Epic) }, label = epic?.name ?: "Epic", placeholder = epic == null, icon = ZkIcons.Layers)
            ZkChip({ onOpen(Property.Labels) }, label = labelsText(issue.labels), placeholder = issue.labels.isEmpty(), icon = ZkIcons.Tag)
            ZkChip(
                { onOpen(Property.Due) },
                label = issue.dueDate?.let { dueLabel(it, today) } ?: "Due date",
                placeholder = issue.dueDate == null,
                icon = ZkIcons.Calendar,
            )
            ZkChip(
                { onOpen(Property.Complexity) },
                label = issue.complexity?.let { COMPLEXITY_LABEL[it] ?: it } ?: "Complexity",
                placeholder = issue.complexity == null,
                icon = ZkIcons.Gauge,
            )
            ZkChip({ onOpen(Property.Parent) }, label = parent ?: "Parent", placeholder = parent == null, icon = ZkIcons.CornerDownRight)
        }
    }
}

private fun labelsText(labels: List<String>): String = when {
    labels.isEmpty() -> "Labels"
    labels.size <= MAX_LABELS_SHOWN -> labels.joinToString(", ")
    else -> "${labels.take(MAX_LABELS_SHOWN).joinToString(", ")} +${labels.size - MAX_LABELS_SHOWN}"
}

/** A quiet line of text with one or two plain actions on its right. */
@Composable
private fun QuietLine(
    text: String,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
    tag: String? = null,
    actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val c = Zk.colors
    Row(
        modifier.fillMaxWidth().padding(start = ZkDimens.page, end = 8.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(text, Modifier.weight(1f, fill = false), style = Zk.type.secondary, color = if (muted) c.t4 else c.t2, maxLines = 3)
        if (tag != null) {
            Spacer(Modifier.width(8.dp))
            ZkText(tag, style = Zk.type.caption, color = c.t3)
        }
        Spacer(Modifier.weight(1f))
        actions.forEach { (label, onClick) ->
            Box(
                Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { ZkText(label, style = Zk.type.label, color = c.t1) }
        }
    }
}

/** Who handles the issue now, whether it is paused, and who it waits on: the lines under the chips. */
@Composable
fun ClaimLines(issue: Issue, ctx: IssueContext, actions: IssueActions, modifier: Modifier = Modifier) {
    val r = ctx.r
    val claim = issue.claim
    val paused = !issue.pausedBy.isNullOrEmpty()
    Column(modifier) {
        if (claim != null) {
            val stale = isStale(claim, ctx.now)
            val holder = r.members[claim.member]?.short
            val pause = !paused && pauseOffered(r, issue.key) && !stale
            QuietLine(
                "Handled by ${claimSummary(claim, holder, ctx.now)}",
                muted = stale,
                tag = if (stale) "Stale" else null,
                actions = buildList {
                    if (ctx.iAmHuman && ctx.canWrite) {
                        if (pause) add("Pause" to { actions.pause(issue.key) })
                        add("Release" to { actions.release(issue.key) })
                    }
                },
            )
        }
        if (paused) {
            val by = if (issue.pausedBy == ctx.me) "you" else ctx.name(issue.pausedBy)
            val ago = issue.pausedAt?.let { " · ${relLong(it, ctx.now)}" }.orEmpty()
            QuietLine(
                "Paused by $by$ago. Agents stop working on it.",
                actions = if (ctx.canWrite) listOf("Resume" to { actions.resume(issue.key) }) else emptyList(),
            )
        }
    }
}

/** The banner on a waiting issue: who it waits on, and a way into the request when it is for you. */
@Composable
fun WaitingBanner(issue: Issue, ctx: IssueContext, modifier: Modifier = Modifier) {
    val waiting = waitingOn(ctx.r, issue.key, ctx.me) ?: return
    val request = ctx.r.requests.values
        .filter { it.issueKey == issue.key && it.state == com.uesteibar.zirkular.replica.AgentRequest.PENDING && (!waiting.mine || it.to == ctx.me) }
        .minByOrNull { it.createdAt }
    QuietLine(
        if (waiting.mine) "Waiting on you" else "Waiting on ${ctx.name(waiting.who)}",
        modifier,
        actions = if (waiting.mine && request != null) listOf("Answer" to { ctx.nav.request(request.id) }) else emptyList(),
    )
}
