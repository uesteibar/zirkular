package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.inbox.Pips
import com.uesteibar.zirkular.ui.inbox.answerNote
import com.uesteibar.zirkular.ui.inbox.answerSummary
import com.uesteibar.zirkular.ui.inbox.answeredCount
import com.uesteibar.zirkular.ui.inbox.askers
import com.uesteibar.zirkular.ui.inbox.mentionPlainText
import com.uesteibar.zirkular.ui.inbox.noteOfAnswer
import com.uesteibar.zirkular.ui.inbox.summarize
import com.uesteibar.zirkular.ui.theme.Zk

private const val RECOMMENDED = "Recommended: "
private const val ANSWER = "Answer"
private const val TITLE_LINES = 2
private const val OPENING_LINES = 2

/** The request's own page holds an answer longer than this. */
private const val ANSWER_LINES = 8
private val BUNDLE_ROW = 44.dp

/** One request on the activity of its issue. The card opens it. */
@Composable
internal fun RequestCard(r: AgentRequest, ends: LineEnds, ctx: IssueContext, names: ChangeNames) {
    val c = Zk.colors
    val stand = remember(r) { requestStand(r) }
    OnLine(ends, ActivityDimens.cardPad + ActivityDimens.cardTop, marks = { LineAvatar(r.from, ctx) }) {
        ActivityCard(Modifier.padding(vertical = ActivityDimens.cardPad), edge = c.line2, onClick = { ctx.nav.request(r.id) }) {
            Column(
                Modifier.padding(
                    start = ActivityDimens.cardSide,
                    end = ActivityDimens.cardSide,
                    top = ActivityDimens.cardTop,
                    bottom = ActivityDimens.cardBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AskHeader(listOf(r), stand.label, stand.icon, waiting = stand == RequestStand.Waiting, ctx, names)
                ZkText(r.title, style = activityBody.copy(fontWeight = FontWeight.SemiBold), maxLines = Int.MAX_VALUE)
                Opening(r, ctx)
                if (stand == RequestStand.Waiting) Waiting(r, ctx) else Ended(r, ctx, names)
            }
        }
    }
}

/** Requests asked together: who asks whom, and a line for each. A line opens its request. */
@Composable
internal fun BundleCard(rs: List<AgentRequest>, ends: LineEnds, ctx: IssueContext, names: ChangeNames) {
    val c = Zk.colors
    val done = answeredCount(rs)
    OnLine(
        ends,
        ActivityDimens.cardPad + ActivityDimens.cardTop,
        // One under the other, so each asker is seen whole.
        marks = { askers(rs).forEach { LineAvatar(it, ctx) } },
    ) {
        ActivityCard(Modifier.padding(vertical = ActivityDimens.cardPad), edge = c.line2) {
            Box(Modifier.padding(horizontal = ActivityDimens.cardSide).padding(top = ActivityDimens.cardTop, bottom = 8.dp)) {
                AskHeader(rs, bundleStand(rs), if (done == rs.size) ZkIcons.Check else ZkIcons.Inbox, waiting = done == 0, ctx, names)
            }
            rs.forEach { r ->
                ZkDivider()
                BundleRow(r, ctx)
            }
        }
    }
}

@Composable
private fun AskHeader(rs: List<AgentRequest>, state: String, icon: ImageVector, waiting: Boolean, ctx: IssueContext, names: ChangeNames) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SentenceText(remember(rs, names) { askParts(rs, names) }, rs.first().createdAt, ctx, Modifier.weight(1f))
        StandChip(state, icon, waiting)
    }
}

private val RequestStand.icon: ImageVector
    get() = when (this) {
        RequestStand.Waiting -> ZkIcons.Inbox
        RequestStand.Answered, RequestStand.Approved, RequestStand.AnsweredElsewhere -> ZkIcons.Check
        RequestStand.Rejected, RequestStand.Withdrawn -> ZkIcons.X
    }

/** Where it stands. Only what still waits is in ink. */
@Composable
private fun StandChip(label: String, icon: ImageVector, waiting: Boolean) {
    val c = Zk.colors
    val ink = if (waiting) c.onInk else c.t2
    Row(
        Modifier.background(if (waiting) c.ink else quietFill, CircleShape).padding(horizontal = 8.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(icon, tint = ink, size = 12.dp)
        ZkText(label, style = Zk.type.caption.copy(fontWeight = FontWeight.Medium), color = ink)
    }
}

/** How the request starts. An answer says little without it. */
@Composable
private fun Opening(r: AgentRequest, ctx: IssueContext) {
    val opening = remember(r, ctx.r.members, ctx.r.projects) { openingText(r)?.let { mentionPlainText(it, ctx.r) }.orEmpty() }
    if (opening.isNotEmpty()) ZkText(opening, style = activityBody, color = Zk.colors.t2, maxLines = OPENING_LINES)
}

/** What the agent of an open request would pick, and the way to answer it when it waits for the reader. */
@Composable
private fun Waiting(r: AgentRequest, ctx: IssueContext) {
    val c = Zk.colors
    Recommended(r)
    if (r.to == ctx.me) {
        Box(
            Modifier
                .padding(top = 4.dp)
                .clip(CircleShape)
                .background(c.ink)
                .clickable(role = Role.Button) { ctx.nav.request(r.id) }
                .heightIn(min = 36.dp)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { ZkText(ANSWER, style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = c.onInk) }
    }
}

@Composable
private fun Recommended(r: AgentRequest) {
    val c = Zk.colors
    val label = remember(r) { recommendedLabel(r) } ?: return
    BasicText(
        buildAnnotatedString {
            append(RECOMMENDED)
            withStyle(SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)) { append(label) }
        },
        style = Zk.type.secondary.copy(color = c.t3),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Who ended the request and when, with what they said. */
@Composable
private fun Ended(r: AgentRequest, ctx: IssueContext, names: ChangeNames) {
    val c = Zk.colors
    val answer = r.answer
    val said = remember(r) { answer?.let { summarize(r, it) } ?: r.withdrawal?.reason }
    val note = remember(r) {
        when {
            answer == null -> null
            answer.via == Answer.VIA_ELSEWHERE -> answer.where
            answer.words.isNullOrEmpty() -> noteOfAnswer(answer)
            else -> null
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
            .background(quietFill, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SentenceText(remember(r, names) { endParts(r, names) }, answer?.at ?: r.withdrawal?.at, ctx)
        if (!said.isNullOrEmpty()) ZkText(said, style = activityBody, maxLines = ANSWER_LINES)
        if (!note.isNullOrEmpty()) ZkText(note, style = Zk.type.secondary, color = c.t2, maxLines = ANSWER_LINES)
    }
}

/** One of the requests asked together, with its answer or what the agent would pick. */
@Composable
private fun BundleRow(r: AgentRequest, ctx: IssueContext) {
    val c = Zk.colors
    val answered = r.state == AgentRequest.ANSWERED
    val state = remember(r) { requestStand(r).label }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { ctx.nav.request(r.id) }
            .semantics { stateDescription = state }
            .heightIn(min = BUNDLE_ROW)
            .padding(horizontal = ActivityDimens.cardSide, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.height(with(LocalDensity.current) { activityBody.lineHeight.toDp() }), contentAlignment = Alignment.Center) { Pips(remember(r) { listOf(r) }) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ZkText(r.title, style = activityBody, color = if (answered) c.t3 else c.t1, maxLines = TITLE_LINES)
            if (answered) BundleAnswer(r) else Recommended(r)
        }
    }
}

@Composable
private fun BundleAnswer(r: AgentRequest) {
    val c = Zk.colors
    val said = remember(r) { answerSummary(r) }
    val note = remember(r) { answerNote(r) }
    BasicText(
        buildAnnotatedString {
            withStyle(SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)) { append(said) }
            if (note.isNotEmpty()) append(" · $note")
        },
        style = Zk.type.secondary.copy(color = c.t3),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
