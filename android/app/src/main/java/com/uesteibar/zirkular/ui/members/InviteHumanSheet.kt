package com.uesteibar.zirkular.ui.members

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.CreatedInvite
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

/**
 * "Invite a human" bottom sheet (`web/src/shell/InviteDialog.tsx` + ZIR-88 demo).
 * Explains first; tapping "Create invite link" calls `POST /api/invites`, then offers Copy and Android Share.
 */
@Composable
fun InviteHumanSheet(
    visible: Boolean,
    credentials: Credentials,
    api: ZirkularApi,
    writeRefusedReason: String?,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inviteUrl by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var inviteCode by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var inviteExpiresAt by rememberSaveable(visible) { mutableLongStateOf(0L) }
    val invite = if (inviteUrl != null && inviteCode != null) {
        CreatedInvite(inviteUrl!!, inviteCode!!, inviteExpiresAt)
    } else {
        null
    }
    var creating by remember(visible) { mutableStateOf(false) }
    var problem by remember(visible) { mutableStateOf<String?>(null) }
    val now = rememberClockMillis(60_000L)

    MemberBottomSheet(
        visible = visible,
        title = "Invite a human",
        onDismiss = onDismiss,
    ) {
        val c = Zk.colors
        val current = invite
        if (current == null) {
            ZkText(
                text = "Creates a link that lets one person join this workspace. It works once and expires after a week.",
                style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = c.t2,
                maxLines = 4,
            )
            if (writeRefusedReason != null) {
                Spacer(Modifier.height(12.dp))
                ZkWriteDisabledNote(writeRefusedReason)
            }
            if (problem != null) {
                Spacer(Modifier.height(10.dp))
                ZkText(problem!!, style = Zk.type.secondary, color = c.t1, maxLines = 3)
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ZkButton(
                    label = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    kind = ZkButtonKind.Secondary,
                    enabled = !creating,
                )
                ZkButton(
                    label = if (creating) "Creating…" else "Create invite link",
                    onClick = {
                        creating = true
                        problem = null
                        scope.launch {
                            runCatching { api.createInvite(credentials) }
                                .onSuccess {
                                    inviteUrl = it.url
                                    inviteCode = it.code
                                    inviteExpiresAt = it.expiresAt
                                }
                                .onFailure { problem = it.message ?: "Could not create the invite" }
                            creating = false
                        }
                    },
                    modifier = Modifier.weight(1.3f),
                    enabled = writeRefusedReason == null,
                    busy = creating,
                )
            }
        } else {
            val fullLink = remember(current.url, credentials.server) {
                resolveInviteUrl(credentials.server, current.url)
            }
            ZkText(
                text = "Send this link to the person. It works once.",
                style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = c.t2,
                maxLines = 3,
            )
            Spacer(Modifier.height(14.dp))
            CodeBox(
                trailing = {
                    PillActionButton(
                        label = "Copy",
                        icon = ZkIcons.Copy,
                        small = true,
                        onClick = {
                            val ok = copyToClipboard(context, "Invite link", fullLink)
                            onToast(if (ok) "Invite link copied" else "Copy failed")
                        },
                    )
                },
            ) {
                ZkText(fullLink, style = Zk.type.mono, color = c.t1, maxLines = 4)
                Spacer(Modifier.height(3.dp))
                ZkText("Expires ${expiresIn(current.expiresAt, now)}", style = Zk.type.caption, color = c.t3)
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ZkButton(
                    label = "Share",
                    icon = MemberIcons.Share2,
                    kind = ZkButtonKind.Secondary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, fullLink)
                        }
                        context.startActivity(Intent.createChooser(share, "Invite a human"))
                    },
                )
                ZkButton(
                    label = "Done",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
