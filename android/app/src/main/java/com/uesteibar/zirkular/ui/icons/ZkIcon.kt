package com.uesteibar.zirkular.ui.icons

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** An icon from [ZkIcons] in one colour. Decorative unless [contentDescription] is given. */
@Composable
fun ZkIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = Zk.colors.t1,
    size: Dp = ZkDimens.icon,
    contentDescription: String? = null,
) {
    Image(icon, contentDescription, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}
