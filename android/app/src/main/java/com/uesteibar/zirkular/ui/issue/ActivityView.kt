package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Comment
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate

private const val NOTHING_BEFORE = "Nothing before"
private const val REPLY_EXCERPT = 90

private val MENTION_TOKEN = Regex("@\\{(\\w+)\\}")

private fun excerpt(text: String, name: (String) -> String): String {
    val named = MENTION_TOKEN.replace(text) { "@" + name(it.groupValues[1]) }
    val flat = named.replace(Regex("\\s+"), " ").trim()
    return if (flat.length > REPLY_EXCERPT) flat.take(REPLY_EXCERPT).trimEnd() + "…" else flat
}

/** Activity: what happened to the issue and what was said, in the order it happened. */
@Composable
fun ActivityView(
    items: List<TimelineItem>,
    ctx: IssueContext,
    onReply: (Comment) -> Unit,
    onDownload: (IssueFile) -> Unit,
) {
    ZkSectionHeader("Activity")
    val names = remember(ctx.r) {
        ChangeNames(
            member = { id -> ctx.r.members[id]?.short ?: "someone" },
            epic = { id -> ctx.r.epics[id]?.name },
            request = { id -> ctx.r.requests[id]?.title },
            due = { day -> dueLabel(day, LocalDate.now()) },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { entry ->
            when (entry) {
                is TimelineItem.Mentioned -> MentionLine(entry, ctx)
                is TimelineItem.Item -> when (val item = entry.item) {
                    is ActivityItem.Line -> ChangeLine(item, ctx, names)
                    is ActivityItem.Comment -> {
                        val comment = ctx.r.comments[ctx.key].orEmpty().firstOrNull { it.id == item.commentId }
                        if (comment != null) CommentView(comment, ctx, onReply, onDownload)
                    }
                    is ActivityItem.Request -> ctx.r.requests[item.requestId]?.let { RequestCard(it, ctx) }
                }
            }
        }
    }
}

@Composable
private fun Bullet() {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(Zk.colors.t4))
    }
}

@Composable
private fun ChangeLine(item: ActivityItem.Line, ctx: IssueContext, names: ChangeNames) {
    val c = Zk.colors
    val actor = ctx.name(item.ev.actor)
    val change = item.change
    var showBefore by remember(item.ev.seq, item.ev.at) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page, vertical = 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            when (change) {
                Change.Paused -> ZkIcon(ZkIcons.Pause, Modifier.size(20.dp), tint = c.t3, size = 14.dp)
                Change.Resumed -> ZkIcon(ZkIcons.Play, Modifier.size(20.dp), tint = c.t3, size = 14.dp)
                else -> Bullet()
            }
            Column(Modifier.weight(1f)) {
                val sentence = "$actor ${changeSentence(change, item.ev.actor, names)}"
                if (change is Change.Description) {
                    Box(Modifier.clickable(role = Role.Button) { showBefore = !showBefore }) {
                        ZkText(sentence, style = Zk.type.secondary, color = c.t2, maxLines = 4)
                    }
                } else {
                    ZkText(sentence, style = Zk.type.secondary, color = c.t2, maxLines = 4)
                }
                ZkText(rel(item.ev.at, ctx.now), style = Zk.type.caption, color = c.t4)
            }
        }
        if (change is Change.Description && showBefore) {
            Box(Modifier.padding(start = 30.dp, top = 4.dp)) {
                if (change.from.isBlank()) ZkText(NOTHING_BEFORE, style = Zk.type.secondary, color = c.t4)
                else Markdown(change.from, ctx.r, ctx.credentials, ctx.nav.links, style = Zk.type.secondary)
            }
        }
    }
}

@Composable
private fun MentionLine(item: TimelineItem.Mentioned, ctx: IssueContext) {
    val c = Zk.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { ctx.nav.issue(item.mention.from) }.padding(horizontal = ZkDimens.page, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Bullet()
        Column(Modifier.weight(1f)) {
            ZkText("${item.mention.from} mentioned this", style = Zk.type.secondary, color = c.t2, maxLines = 2)
            ZkText(rel(item.mention.at, ctx.now), style = Zk.type.caption, color = c.t4)
        }
    }
}

@Composable
private fun CommentView(comment: Comment, ctx: IssueContext, onReply: (Comment) -> Unit, onDownload: (IssueFile) -> Unit) {
    val c = Zk.colors
    val author = ctx.r.members[comment.authorId]
    val files = ctx.r.files.values.filter { it.commentId == comment.id }
    Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (author != null) ZkAvatar(author.avatar, author.isAgent, size = 24.dp, image = author.avatarImage)
            ZkText(author?.short ?: "someone", style = Zk.type.bodyStrong)
            ZkText(rel(comment.at, ctx.now), style = Zk.type.secondary, color = c.t4)
        }
        if (comment.replyTo != null) {
            val quoted = ctx.r.comments[ctx.key].orEmpty().firstOrNull { it.id == comment.replyTo }
            Row(Modifier.fillMaxWidth().padding(start = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(2.dp).heightIn(min = 18.dp).background(c.line2))
                Column(Modifier.weight(1f)) {
                    ZkText(ctx.name(comment.replyToAuthor ?: quoted?.authorId), style = Zk.type.secondary, color = c.t3)
                    quoted?.let { ZkText(excerpt(it.body, ctx::name), style = Zk.type.secondary, color = c.t3, maxLines = 2) }
                }
            }
        }
        Markdown(comment.body, ctx.r, ctx.credentials, ctx.nav.links)
        files.forEach { file ->
            if (mediaKind(file) != null) {
                FileMedia(file, file.name, ctx.credentials, ctx.nav.picture)
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button) { onDownload(file) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ZkIcon(ZkIcons.FileText, tint = c.t2, size = 18.dp)
                    ZkText(file.name, color = c.t2)
                }
            }
        }
        Row(
            Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp)).clickable(enabled = ctx.canWrite, role = Role.Button) { onReply(comment) }.padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkIcon(ZkIcons.Reply, tint = c.t3, size = 16.dp)
            ZkText("Reply", style = Zk.type.secondary, color = c.t3)
        }
    }
}

/** A request an agent put to someone on this issue: what it asks and its state, opening the request. */
@Composable
private fun RequestCard(request: AgentRequest, ctx: IssueContext) {
    val c = Zk.colors
    val state = when (request.state) {
        AgentRequest.PENDING -> if (request.to == ctx.me) "Waiting on you" else "Waiting on ${ctx.name(request.to)}"
        AgentRequest.ANSWERED -> "Answered"
        else -> "Withdrawn"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.wash)
            .clickable(role = Role.Button) { ctx.nav.request(request.id) }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ZkIcon(ZkIcons.MessageSquare, tint = c.t2)
        Column(Modifier.weight(1f)) {
            ZkText(request.title, maxLines = 2)
            ZkText("${ctx.name(request.from)} · $state · ${rel(request.createdAt, ctx.now)}", style = Zk.type.secondary, color = c.t3, maxLines = 2)
        }
        ZkIcon(ZkIcons.ChevronRight, tint = c.t4, size = 18.dp)
    }
}
