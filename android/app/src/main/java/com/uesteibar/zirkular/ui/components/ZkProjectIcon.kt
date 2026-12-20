package com.uesteibar.zirkular.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

private val iconsByName: Map<String, ImageVector> by lazy { ZkIcons.all.toMap() }

/**
 * The icon a project wears, matching `web/src/ui/ProjectIcon.tsx`:
 * a personal project always shows a lock; a shared one shows its named icon, falling back to `box`
 * for null or unknown icon names from a newer server.
 */
fun projectIconOf(project: Project?): ImageVector {
    if (isPersonal(project)) return ZkIcons.Lock
    val name = project?.icon
    return if (!name.isNullOrEmpty()) iconsByName[name] ?: ZkIcons.Box else ZkIcons.Box
}

/** Draws a project's icon wherever a project is named (ZIR-91). */
@Composable
fun ZkProjectIcon(
    project: Project?,
    modifier: Modifier = Modifier,
    tint: Color = Zk.colors.t2,
    size: Dp = 18.dp,
    contentDescription: String? = null,
) {
    ZkIcon(
        icon = projectIconOf(project),
        modifier = modifier,
        tint = tint,
        size = size,
        contentDescription = contentDescription,
    )
}
