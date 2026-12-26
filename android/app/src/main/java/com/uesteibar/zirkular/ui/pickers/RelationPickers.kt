package com.uesteibar.zirkular.ui.pickers

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.theme.Zk

const val ADD_RELATION = "Add relation"
private const val DISABLED_ALPHA = 0.4f

/**
 * The two steps of a new relation on issue [key]: which kind, while [choosingKind], then which issue, once [kind] is
 * chosen. [writeRefusedReason] (offline) keeps a pick from sending and says why at the top.
 */
@Composable
fun RelationPickers(
    choosingKind: Boolean,
    kind: RelationKind?,
    key: String,
    replica: Replica,
    writeRefusedReason: String?,
    onKind: (RelationKind) -> Unit,
    onPick: (RelationKind, String) -> Unit,
    onDismiss: () -> Unit,
) {
    ZkPickerCard(choosingKind, ADD_RELATION, onDismiss, "", {}, searchable = false) {
        pickerNotes(writeRefusedReason)
        items(RelationKind.entries.size, key = { RelationKind.entries[it].name }) { i ->
            val choice = RelationKind.entries[i]
            ZkPickerRow(choice.menu, onClick = { onKind(choice) })
        }
    }
    // The card keeps its words while it closes, when [kind] is gone already.
    var shown by rememberSaveable(key) { mutableStateOf(kind ?: RelationKind.BlockedBy) }
    if (kind != null) shown = kind
    var query by rememberSaveable(kind != null) { mutableStateOf("") }
    val options = relationOptions(replica, shown, key, query)
    ZkPickerCard(kind != null, shown.label, onDismiss, query, { query = it }, searchPlaceholder = "${shown.label}… key or title") {
        pickerNotes(writeRefusedReason)
        items(options.size, key = { options[it].issue.key }) { i ->
            val o = options[i]
            Row(
                Modifier.fillMaxWidth().then(if (o.problem != null) Modifier.alpha(DISABLED_ALPHA) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkPickerRow(
                    "${o.issue.key} ${o.issue.title}",
                    onClick = {
                        if (o.problem == null && writeRefusedReason == null) {
                            onPick(shown, o.issue.key)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    leading = { StatusGlyph(IssueStatus.entries.first { it.wire == o.issue.status }, size = 18.dp) },
                )
                o.problem?.let { ZkText(it.note, Modifier.padding(end = 20.dp), style = Zk.type.caption, color = Zk.colors.t3) }
            }
        }
    }
}
