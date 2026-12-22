package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Comment
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.COMMENT_LINES
import com.uesteibar.zirkular.ui.components.Clamp
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.inbox.mentionPlainText
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.theme.Zk

private const val FOR_YOU = "For you"
private val REPLY_ICON = 16.dp
private val FOR_YOU_DOT = 6.dp
private val QUOTE_BAR = 2.dp

/** More of the quoted comment than one line can hold. */
private const val QUOTE_CHARS = 200

/** How far a For you card's border goes from the usual one to the text's quietest grey. */
private const val FOR_YOU_EDGE = 0.35f

/** What the reader can do with a comment. */
internal class CommentActions(
    val reply: (Comment) -> Unit,
    val download: (IssueFile) -> Unit,
    /** Goes to another comment of the page. */
    val jump: (String) -> Unit,
)

@Composable
internal fun CommentCard(
    comment: Comment,
    /** The comment this one answers, when the replica has it. */
    quoted: Comment?,
    ends: LineEnds,
    ctx: IssueContext,
    spot: CommentSpot,
    forYou: Boolean,
    actions: CommentActions,
) {
    val c = Zk.colors
    val files = remember(ctx.r.files, comment.id) { ctx.r.files.values.filter { it.commentId == comment.id } }
    val name = ctx.name(comment.authorId)
    OnLine(ends, ActivityDimens.cardPad + ActivityDimens.cardTop, marks = { LineAvatar(comment.authorId, ctx) }) {
        ActivityCard(
            Modifier.padding(vertical = ActivityDimens.cardPad).spot(spot),
            edge = if (forYou) lerp(c.line2, c.t4, FOR_YOU_EDGE) else c.line,
            // A clip would also cut the touch area of Reply.
            clips = false,
        ) {
            Column(
                Modifier.padding(
                    start = ActivityDimens.cardSide,
                    end = ActivityDimens.cardSide,
                    top = ActivityDimens.cardTop,
                    bottom = ActivityDimens.cardBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SentenceText(remember(comment.authorId, name) { listOf(Part.Actor(comment.authorId, name)) }, comment.at, ctx, Modifier.weight(1f))
                    if (forYou) ForYouTag()
                    // A comment the server does not have yet cannot be answered.
                    if (!comment.local) {
                        ZkIconButton(
                            ZkIcons.Reply,
                            "Reply to $name",
                            { actions.reply(comment) },
                            Modifier.taking(REPLY_ICON, sentenceLine),
                            look = ZkButtonLook.Plain,
                            iconSize = REPLY_ICON,
                            enabled = ctx.canWrite,
                            tint = c.t3,
                        )
                    }
                }
                if (comment.replyTo != null) ReplyQuote(comment, quoted, ctx, actions.jump)
                Clamp(COMMENT_LINES, lineHeight = activityBody.lineHeight, surface = c.surface) {
                    Markdown(comment.body, ctx.r, ctx.credentials, ctx.nav.links, style = activityBody)
                }
                if (files.isNotEmpty()) {
                    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        files.forEach { file ->
                            if (mediaKind(file) != null) FileMedia(file, file.name, ctx.credentials, ctx.nav.picture) else FileRow(file) { actions.download(file) }
                        }
                    }
                }
            }
        }
    }
}

/** Says that a comment reached the reader. */
@Composable
private fun ForYouTag() {
    val c = Zk.colors
    Row(
        Modifier.heightIn(min = sentenceLine),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(FOR_YOU_DOT).background(c.ink, CircleShape))
        ZkText(FOR_YOU, style = Zk.type.caption, color = c.t2)
    }
}

/** One line on a reply: who it answers and the start of that comment. Without that comment, only who. */
@Composable
private fun ReplyQuote(comment: Comment, quoted: Comment?, ctx: IssueContext, jump: (String) -> Unit) {
    val c = Zk.colors
    val who = ctx.name(comment.replyToAuthor ?: quoted?.authorId)
    val words = remember(who, quoted?.body, ctx.r.members, ctx.r.projects, c.isDark) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = c.t2, fontWeight = FontWeight.Medium)) { append(who) }
            if (quoted != null) append("  " + mentionPlainText(quoted.body, ctx.r).take(QUOTE_CHARS))
        }
    }
    val opens = if (quoted != null) {
        Modifier.clickable(role = Role.Button, onClickLabel = "Go to $who’s comment") { jump(quoted.id) }
    } else {
        Modifier
    }
    BasicText(
        words,
        Modifier
            .fillMaxWidth()
            .then(opens)
            .drawBehind { drawRect(c.line2, size = Size(QUOTE_BAR.toPx(), size.height)) }
            .padding(start = QUOTE_BAR + 8.dp, top = 1.dp, bottom = 1.dp),
        style = Zk.type.secondary.copy(color = c.t3),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FileRow(file: IssueFile, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ZkIcon(ZkIcons.FileText, tint = c.t2, size = 18.dp)
        ZkText(file.name, style = activityBody, color = c.t2)
    }
}

/** Takes only this much room and centres what is larger over it, so a full touch area does not make a card taller. */
private fun Modifier.taking(width: Dp, height: Dp) = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints())
    val w = width.roundToPx()
    val h = height.roundToPx()
    layout(w, h) { placeable.place((w - placeable.width) / 2, (h - placeable.height) / 2) }
}
