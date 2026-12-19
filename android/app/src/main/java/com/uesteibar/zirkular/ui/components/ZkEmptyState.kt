package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** A centred block for a page with nothing to show: an icon tile, a title, a line, maybe an action. */
@Composable
fun ZkEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = Zk.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(48.dp).background(c.hover, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            ZkIcon(icon, tint = c.t2, size = 22.dp)
        }
        Spacer(Modifier.height(16.dp))
        ZkText(title, style = Zk.type.bodyStrong, align = TextAlign.Center, maxLines = 2)
        if (message != null) {
            Spacer(Modifier.height(6.dp))
            ZkText(message, Modifier.widthIn(max = 300.dp), style = Zk.type.secondary, color = c.t3, align = TextAlign.Center, maxLines = 4)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            ZkButton(actionLabel, onAction, kind = ZkButtonKind.Secondary)
        }
    }
}

/** The empty state for a server that cannot be reached. */
@Composable
fun ZkOfflineState(modifier: Modifier = Modifier, message: String = "The server can't be reached. Check that this phone is on the same network.", onRetry: (() -> Unit)? = null) {
    ZkEmptyState(ZkIcons.WifiOff, "You're offline", modifier, message, if (onRetry != null) "Try again" else null, onRetry)
}
