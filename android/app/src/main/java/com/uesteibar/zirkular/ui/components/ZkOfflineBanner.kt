package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.OFFLINE_WRITE_REASON
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/**
 * Monochrome top banner driven by [ConnectionState]: appears whenever the sync stream is offline,
 * telling the user they are reading cached data and writes are disabled until reconnected.
 */
@Composable
fun ZkOfflineBanner(
    connection: ConnectionState,
    modifier: Modifier = Modifier,
    message: String = OFFLINE_WRITE_REASON,
    onRetry: (() -> Unit)? = null,
    includeStatusBar: Boolean = true,
) {
    val c = Zk.colors
    AnimatedVisibility(
        visible = connection == ConnectionState.Offline,
        modifier = modifier,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(c.wash)
                .then(if (includeStatusBar) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZkDimens.page, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZkIcon(ZkIcons.WifiOff, tint = c.t2, size = 16.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    ZkText("Offline", style = Zk.type.secondary.copy(color = c.t1), color = c.t1)
                    ZkText(message, style = Zk.type.secondary, color = c.t3, maxLines = 2)
                }
                if (onRetry != null) {
                    Spacer(Modifier.width(8.dp))
                    ZkText(
                        "Retry",
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onRetry)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        style = Zk.type.label,
                        color = c.t1,
                    )
                }
            }
            ZkDivider()
        }
    }
}

/** Inline reason shown beside disabled write controls whenever [reason] is non-null (e.g. offline). */
@Composable
fun ZkWriteDisabledNote(reason: String?, modifier: Modifier = Modifier) {
    if (reason == null) return
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(c.wash)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ZkIcon(ZkIcons.WifiOff, tint = c.t3, size = 15.dp)
        ZkText(reason, style = Zk.type.secondary, color = c.t3, maxLines = 2)
    }
}

/** Full-page [ZkOfflineState] wired to [ReplicaState] for screens that have no cached data yet. */
@Composable
fun ZkReplicaOfflineState(
    state: ReplicaState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ZkOfflineState(
        modifier = modifier,
        message = state.lastError ?: "The server can't be reached. Check that this phone is on the same network.",
        onRetry = onRetry,
    )
}
