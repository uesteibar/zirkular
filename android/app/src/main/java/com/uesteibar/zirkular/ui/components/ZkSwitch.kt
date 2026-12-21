package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk

private val TrackWidth = 40.dp
private val TrackHeight = 24.dp
private val Thumb = 18.dp
private val Inset = 3.dp

/** The on/off control: an ink track with a light thumb when on, a plain outlined track when off. */
@Composable
fun ZkSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = Zk.colors
    val track by animateColorAsState(if (checked) c.ink else c.bg, label = "switch-track")
    val thumb by animateColorAsState(if (checked) c.onInk else c.t3, label = "switch-thumb")
    val x by animateDpAsState(if (checked) TrackWidth - Thumb - Inset else Inset, label = "switch-thumb-x")
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(TrackWidth, TrackHeight)
            .clip(CircleShape)
            .background(track)
            .border(1.dp, if (checked) c.ink else c.line2, CircleShape)
            .then(
                if (onCheckedChange != null) {
                    Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            Modifier
                .offset(x = x, y = (TrackHeight - Thumb) / 2)
                .size(Thumb)
                .clip(CircleShape)
                .background(thumb),
        )
    }
}

/** A list row whose whole width toggles its switch. */
@Composable
fun ZkSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    ZkRow(
        title = title,
        subtitle = subtitle,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.6f)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        trailing = { ZkSwitch(checked = checked, onCheckedChange = null, enabled = enabled) },
    )
}
