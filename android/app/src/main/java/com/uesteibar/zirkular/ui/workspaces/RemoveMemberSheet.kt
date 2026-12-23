package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.runtime.Composable
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import kotlinx.coroutines.CoroutineScope

/** Asks before [member] is taken out of [workspace], or before the reader ([meId]) leaves it. */
@Composable
fun RemoveMemberSheet(
    member: Member?,
    meId: String,
    workspace: Workspace?,
    actions: WorkspaceActions,
    scope: CoroutineScope,
    onRemoved: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (workspace == null) return
    AskFirst(
        about = member,
        title = { if (it.id == meId) "Leave ${workspace.name}?" else "Remove ${it.name} from ${workspace.name}?" },
        message = {
            if (it.id == meId) {
                "Issues assigned to you here are unassigned, and questions waiting for you are withdrawn. Your comments and history stay. To come back you need a new invite."
            } else {
                "Issues assigned to ${it.short} here are unassigned" +
                    (if (it.isAgent) {
                        ", and open questions from ${it.short} are withdrawn"
                    } else {
                        ", and questions waiting for ${it.short} are withdrawn"
                    }) +
                    ". Comments and history stay. " +
                    "To come back, ${it.short} needs a new ${if (it.isAgent) "connect code" else "invite"}."
            }
        },
        confirmLabel = { if (it.id == meId) "Leave" else "Remove" },
        scope = scope,
        act = { if (it.id == meId) actions.leave(workspace, it) else actions.remove(workspace, it) },
        onDone = onRemoved,
        onDismiss = onDismiss,
    )
}
