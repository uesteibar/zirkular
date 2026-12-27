package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

private const val DISABLED_ALPHA = 0.4f

/** How a chip sits. */
enum class ZkChipLook {
    /** Grey stadium, as in a sheet's property tray. */
    Filled,
    /** White stadium with a shadow, as the team chip in a sheet's header. */
    Floating,
    /** Blue stadium: a due date that comes from words. */
    Due,
}

/**
 * A property chip: icon and label in a stadium. [placeholder] greys the label for a property
 * that has no value yet ("Status", "Assignee"). With no label the chip is a round icon button. With no
 * [onClick] the chip only shows its value; a chip not [enabled] is dimmed and does nothing.
 */
@Composable
fun ZkChip(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    placeholder: Boolean = false,
    look: ZkChipLook = ZkChipLook.Filled,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = Zk.colors
    val surface = when (look) {
        ZkChipLook.Filled -> Modifier.clip(CircleShape).background(c.sel)
        ZkChipLook.Floating -> Modifier.zkFloating(CircleShape)
        ZkChipLook.Due -> Modifier.clip(CircleShape).background(c.dueFill)
    }
    val ink = c.dueInk.takeIf { look == ZkChipLook.Due }
    val round = label == null
    Row(
        modifier
            .heightIn(min = ZkDimens.chip)
            .then(if (round) Modifier.width(ZkDimens.chip) else Modifier)
            .then(surface)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(horizontal = if (round) 0.dp else 11.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leading != null -> Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { leading() }
            icon != null -> ZkIcon(icon, tint = ink ?: if (placeholder) c.t3 else c.t2, size = 16.dp)
        }
        if (label != null) ZkText(label, style = Zk.type.label, color = ink ?: if (placeholder) c.t3 else c.t1)
        if (trailingIcon != null) ZkIcon(trailingIcon, tint = c.t3, size = 14.dp)
    }
}

/** The quiet tray that holds a sheet's chips, scrolling sideways when they overflow. */
@Composable
fun ZkChipTray(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Zk.colors.wash)
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
