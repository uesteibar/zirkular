package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk

private const val MOST = 99

/** [WorkspaceIndicator.Count]: how much waits in the [others], on the corner of the pill. */
@Composable
fun BoxScope.WaitingCount(others: List<WorkspaceWaiting>) {
    val count = others.sumOf { it.count }
    if (count == 0) return
    val c = Zk.colors
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .offset(x = 10.dp, y = (-7).dp)
            .height(22.dp)
            .widthIn(min = 22.dp)
            .clip(CircleShape)
            .background(c.ink)
            .border(2.dp, c.bg, CircleShape)
            .padding(horizontal = 6.dp)
            .clearAndSetSemantics { contentDescription = "$count new in other workspaces" },
        contentAlignment = Alignment.Center,
    ) {
        ZkText(
            if (count > MOST) "$MOST+" else "$count",
            style = Zk.type.caption.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
            color = c.onInk,
        )
    }
}
