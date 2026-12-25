package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.text.TextField
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk

private const val SOMEONE = "Someone"
private const val VIEW_THEIRS = "View their version"
private const val HIDE_THEIRS = "Hide their version"
private const val USE_THEIRS = "Use theirs"
private const val EMPTY_VERSION = "Empty"

/**
 * Under a field someone else changed while you typed in it, once you leave it: who did, their version and a way to
 * take it. The web's `Clash`. [theirText] draws their version.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlsoEdited(
    field: TextField,
    members: Map<String, Member>,
    modifier: Modifier = Modifier,
    theirText: @Composable (String) -> Unit,
) {
    val theirs = field.theirs ?: return
    if (field.focused) return
    val c = Zk.colors
    var open by remember(field) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ZkText(
                "${theirs.by?.let { members[it]?.short } ?: SOMEONE} also edited this.",
                Modifier.padding(end = 8.dp),
                style = Zk.type.secondary,
                color = c.t3,
            )
            QuietAction(if (open) HIDE_THEIRS else VIEW_THEIRS) { open = !open }
        }
        if (open) {
            Column(Modifier.fillMaxWidth().heightIn(min = 24.dp).padding(vertical = 4.dp)) {
                if (theirs.text.isBlank()) ZkText(EMPTY_VERSION, color = c.t4) else theirText(theirs.text)
            }
            QuietAction(USE_THEIRS, field::useTheirs)
        }
    }
}

/** A plain action in the text's own column, with a touch target taller than its words. */
@Composable
private fun QuietAction(label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.CenterStart) {
        ZkText(label, style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = Zk.colors.t1)
    }
}
