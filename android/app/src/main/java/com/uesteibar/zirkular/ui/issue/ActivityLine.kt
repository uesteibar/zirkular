package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlin.math.roundToInt

/** The sizes the items of Activity share: a column of avatars on one line, and what happened to its right. */
internal object ActivityDimens {
    val avatar = 18.dp

    /** From the avatar to where every sentence and card starts. */
    val gap = 10.dp

    /** Page colour kept between a mark and the line. */
    val ring = 3.dp
    val line = 1.dp

    /** Room above and below a sentence, and above and below a card. */
    val eventPad = 6.dp
    val cardPad = 8.dp

    val cardRadius = 14.dp
    val cardTop = 10.dp
    val cardSide = 12.dp
    val cardBottom = 12.dp
}

/** Which ends of the line an item holds: it starts at the first item's mark and stops at the last one's. */
@Immutable
internal data class LineEnds(val first: Boolean, val last: Boolean)

/** What was said, a step below the page's own text. */
internal val activityBody: TextStyle
    @Composable get() = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 21.sp)

/** The height of a line of a sentence, at the reader's font size. */
internal val sentenceLine: Dp
    @Composable get() = with(LocalDensity.current) { Zk.type.secondary.lineHeight.toDp() }

/**
 * An item of Activity: its [marks] on the line, centred on a first line of text that starts [firstLine] below the
 * item's top, and [content] beside them. Each item draws its own piece of the line, so the pieces join.
 */
@Composable
internal fun OnLine(
    ends: LineEnds,
    firstLine: Dp,
    marks: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val c = Zk.colors
    // Dark's hairline almost disappears on the page.
    val color = if (c.isDark) c.line2 else c.line
    val top = firstLine + (sentenceLine - ActivityDimens.avatar) / 2
    Row(
        modifier
            .fillMaxWidth()
            .drawBehind {
                val width = ActivityDimens.line.toPx().roundToInt().coerceAtLeast(1).toFloat()
                val x = ((ZkDimens.page + ActivityDimens.avatar / 2).toPx() - width / 2).roundToInt().toFloat()
                val from = if (ends.first) top.toPx() else 0f
                val to = if (ends.last) top.toPx() else size.height
                if (to > from) drawRect(color, Offset(x, from), Size(width, to - from))
            }
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.spacedBy(ActivityDimens.gap),
    ) {
        Column(
            Modifier
                .padding(top = top - ActivityDimens.ring)
                .width(ActivityDimens.avatar)
                .background(c.bg)
                .padding(vertical = ActivityDimens.ring)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(ActivityDimens.ring),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = marks,
        )
        Box(Modifier.weight(1f)) { content() }
    }
}

/** Who did it, on the line. Someone the replica does not know keeps their place. */
@Composable
internal fun LineAvatar(id: String, ctx: IssueContext) {
    val member = ctx.r.members[id]
    if (member != null) ZkAvatar(member, size = ActivityDimens.avatar)
    else ZkAvatar(avatar = "", isAgent = false, size = ActivityDimens.avatar)
}
