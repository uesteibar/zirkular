package com.uesteibar.zirkular.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.EpicProgress
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.epicProgress
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** How far along [epic] is, all of its issues counted, whatever a list with it shows. */
fun progressOf(r: Replica, epic: Epic): EpicProgress = epicProgress(projectIssues(r, epic.projectId, epic.id))

fun progressWords(progress: EpicProgress): String = "${progress.done} of ${progress.total} done"

@Composable
fun EpicProgressMark(progress: EpicProgress) = Row(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val c = Zk.colors
    ZkText(progressWords(progress), style = Zk.type.secondary, color = c.t3)
    Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(c.line2)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.share.toFloat()).clip(CircleShape).background(c.t2))
    }
}

/** An epic's `…`, with its menu. */
@Composable
fun EpicMenuButton(epic: Epic, inAList: Boolean, writeRefusedReason: String?, onAction: (EpicMenuAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ZkIconButton(
            ZkIcons.Ellipsis,
            "Menu of ${epic.name}",
            { open = true },
            look = ZkButtonLook.Plain,
            size = 40.dp,
            iconSize = 18.dp,
            tint = Zk.colors.t2,
        )
        EpicMenuPopover(open, onDismiss = { open = false }, epic, inAList, writeRefusedReason, onAction)
    }
}
