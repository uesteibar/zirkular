package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** A group's small grey header, with an optional count and trailing control. */
@Composable
fun ZkSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Zk.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = ZkDimens.page, end = ZkDimens.page - 8.dp, top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(title, Modifier.semantics { heading() }, style = Zk.type.secondary, color = c.t3)
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            ZkText("$count", style = Zk.type.secondary, color = c.t4)
        }
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * A list row, 48 dp: a leading glyph (a status, an icon) in a 28 dp column, a title with an
 * optional line under it, and trailing content (an avatar, a count, a check).
 */
@Composable
fun ZkRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .then(if (selected) Modifier.background(c.sel) else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = ZkDimens.page, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(Modifier.widthIn(min = 28.dp), contentAlignment = Alignment.CenterStart) { leading() }
        }
        Column(Modifier.weight(1f)) {
            ZkText(title)
            if (subtitle != null) ZkText(subtitle, style = Zk.type.secondary, color = c.t3)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}
