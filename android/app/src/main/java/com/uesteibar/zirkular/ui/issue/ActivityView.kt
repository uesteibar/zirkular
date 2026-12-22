package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Comment
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.daily.rememberToday
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Lets the page take its height before it scrolls to a comment. */
private const val SETTLE_MS = 120L

/** Activity: what happened to the issue and what was said, in the order it happened. */
@Composable
fun ActivityView(
    items: List<TimelineItem>,
    ctx: IssueContext,
    onReply: (Comment) -> Unit,
    onDownload: (IssueFile) -> Unit,
    forYouComments: Set<String> = emptySet(),
    focusCommentId: String? = null,
    /** The page the activity is on, which a jump scrolls. */
    page: ScrollState,
    newestFirst: Boolean,
    onToggleOrder: () -> Unit,
) {
    val c = Zk.colors
    val orderLabel = if (newestFirst) "Newest first" else "Oldest first"
    val orderDescription = "Order: ${orderLabel.lowercase()}. Change for every issue"
    ZkSectionHeader(
        "Activity",
        trailing = {
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .clickable(role = Role.Button, onClickLabel = orderDescription, onClick = onToggleOrder)
                    .semantics { contentDescription = orderDescription }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ZkIcon(ZkIcons.ArrowDownUp, tint = c.t3, size = 14.dp)
                ZkText(orderLabel, style = Zk.type.secondary, color = c.t3)
            }
        },
    )
    val today = rememberToday()
    val names = remember(ctx.r, today) {
        ChangeNames(
            member = { id -> ctx.r.members[id]?.short ?: "someone" },
            epic = { id -> ctx.r.epics[id]?.name },
            request = { id -> ctx.r.requests[id]?.title },
            due = { dueLabel(it, today) },
        )
    }
    val comments = remember(ctx.r.comments, ctx.key) { ctx.r.comments[ctx.key].orEmpty().associateBy { it.id } }
    // The line ends at the last thing that shows, so what the replica lacks is left out first.
    val shown = remember(items, comments, ctx.r.requests) { items.filter { it.isHere(comments, ctx.r.requests) } }
    val built = rememberBuilt(shown.size)
    val total by rememberUpdatedState(shown.size)
    val spots = remember { mutableMapOf<String, CommentSpot>() }
    val scope = rememberCoroutineScope()
    val actions = CommentActions(
        reply = onReply,
        download = onDownload,
        jump = { id ->
            scope.launch {
                // Newest first, the quoted comment can be below what is built so far.
                if (id !in spots) {
                    built.intValue = WHOLE
                    // One frame composes it, and by the next it is laid out.
                    repeat(2) { withFrameNanos {} }
                }
                spots[id]?.let { spot ->
                    spot.scrollTo(page.viewportSize)
                    spot.flash()
                }
            }
        },
    )
    // Once for each visit: coming back from a page opened here leaves the reader where they were.
    var arrived by rememberSaveable { mutableStateOf(false) }
    val focusIsHere = focusCommentId != null && shown.any { it.isComment(focusCommentId) }
    LaunchedEffect(focusCommentId, focusIsHere) {
        if (arrived || !focusIsHere) return@LaunchedEffect
        // The whole list, or a comment near its end could not come to the middle of the page.
        snapshotFlow { built.intValue >= total }.first { it }
        delay(SETTLE_MS)
        arrived = true
        spots[focusCommentId]?.scrollTo(page.viewportSize)
        (forYouComments + setOfNotNull(focusCommentId)).forEach { id -> spots[id]?.let { launch { it.flash() } } }
    }
    val near = remember(page) { NearScreen(page) }
    Column(near.list) {
        // Read here, so that a new batch composes the list and nothing around it.
        shown.take(built.intValue).forEachIndexed { i, entry ->
            key(entry.key) {
                val ends = LineEnds(first = i == 0, last = i == shown.lastIndex)
                Box(Modifier.drawnWhen(near)) {
                    when (entry) {
                        is TimelineItem.Mentioned -> MentionLine(entry.mention, ends, ctx)
                        is TimelineItem.Item -> when (val item = entry.item) {
                            is ActivityItem.Line -> ChangeLine(item, ends, ctx, names)
                            is ActivityItem.Comment -> {
                                val comment = comments.getValue(item.commentId)
                                CommentCard(
                                    comment = comment,
                                    quoted = comments[comment.replyTo],
                                    ends = ends,
                                    ctx = ctx,
                                    spot = remember { spots.getOrPut(comment.id, ::CommentSpot) },
                                    forYou = comment.id in forYouComments,
                                    actions = actions,
                                )
                            }
                            is ActivityItem.Request -> RequestCard(ctx.r.requests.getValue(item.requestId), ends, ctx, names)
                            is ActivityItem.Bundle -> BundleCard(item.requestIds.mapNotNull { ctx.r.requests[it] }, ends, ctx, names)
                        }
                    }
                }
            }
        }
    }
}

private fun TimelineItem.isComment(id: String): Boolean =
    ((this as? TimelineItem.Item)?.item as? ActivityItem.Comment)?.commentId == id

private fun TimelineItem.isHere(comments: Map<String, Comment>, requests: Map<String, AgentRequest>): Boolean =
    when (val item = (this as? TimelineItem.Item)?.item) {
        is ActivityItem.Comment -> item.commentId in comments
        is ActivityItem.Request -> item.requestId in requests
        is ActivityItem.Bundle -> item.requestIds.any { it in requests }
        is ActivityItem.Line, null -> true
    }

/** What an item is about: its state, such as an open diff, stays with it when others arrive before it. */
private val TimelineItem.key: Any
    get() = when (this) {
        is TimelineItem.Mentioned -> mention
        is TimelineItem.Item -> when (val item = item) {
            is ActivityItem.Line -> item.ev.seq to item.change
            is ActivityItem.Comment -> item.commentId
            is ActivityItem.Request -> item.requestId
            is ActivityItem.Bundle -> item.requestIds.first()
        }
    }
