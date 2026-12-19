package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/** Text in the theme's type, one line with an ellipsis unless told otherwise. */
@Composable
fun ZkText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Zk.type.body,
    color: Color = Zk.colors.t1,
    maxLines: Int = 1,
    align: TextAlign = TextAlign.Start,
) {
    BasicText(
        text,
        modifier,
        style = style.copy(color = color, textAlign = align),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A one-pixel line between groups. [inset] indents it from the start. */
@Composable
fun ZkDivider(modifier: Modifier = Modifier, inset: Dp = 0.dp, color: Color = Zk.colors.line) {
    val px = with(LocalDensity.current) { 1f.toDp() }
    Box(modifier.padding(start = inset).fillMaxWidth().height(px).background(color))
}

/** How a round icon button sits on the page. */
enum class ZkButtonLook {
    /** A white disc with a shadow: back buttons, the search button, a sheet's close. */
    Floating,
    /** A flat grey disc: a picker card's close. */
    Filled,
    /** Just the icon. */
    Plain,
}

/** A round icon button. */
@Composable
fun ZkIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    look: ZkButtonLook = ZkButtonLook.Floating,
    size: Dp = ZkDimens.control,
    iconSize: Dp = ZkDimens.icon,
    enabled: Boolean = true,
    tint: Color = Zk.colors.t1,
) {
    val c = Zk.colors
    val surface = when (look) {
        ZkButtonLook.Floating -> Modifier.zkFloating(CircleShape)
        ZkButtonLook.Filled -> Modifier.clip(CircleShape).background(c.sel)
        ZkButtonLook.Plain -> Modifier.clip(CircleShape)
    }
    Box(
        modifier
            .size(size)
            .then(surface)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = contentDescription, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(icon, Modifier.alpha(if (enabled) 1f else 0.4f), tint = tint, size = iconSize)
    }
}

/** One action of a [ZkIconCluster] or a top bar. */
data class ZkAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** Icon buttons sharing one white pill, as at the top right of every Linear page. */
@Composable
fun ZkIconCluster(actions: List<ZkAction>, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    if (actions.size == 1) {
        val a = actions.single()
        ZkIconButton(a.icon, a.label, a.onClick, modifier)
        return
    }
    Row(modifier.height(ZkDimens.control).zkFloating(CircleShape).padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        actions.forEach { a -> ZkIconButton(a.icon, a.label, a.onClick, Modifier.width(40.dp), look = ZkButtonLook.Plain, size = 40.dp) }
    }
}

/** What a [ZkButton] looks like. */
enum class ZkButtonKind {
    /** Ink fill: the one thing to do on a screen. */
    Primary,
    /** White with a shadow. */
    Secondary,
    /** Only text. */
    Text,
}

/** A stadium button with a label and an optional leading icon. */
@Composable
fun ZkButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ZkButtonKind = ZkButtonKind.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    val c = Zk.colors
    val (fill, ink) = when (kind) {
        ZkButtonKind.Primary -> Modifier.clip(CircleShape).background(c.ink) to c.onInk
        ZkButtonKind.Secondary -> Modifier.zkFloating(CircleShape) to c.t1
        ZkButtonKind.Text -> Modifier.clip(CircleShape) to c.t2
    }
    Row(
        modifier
            .height(48.dp)
            .then(fill)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            ZkSpinner(color = ink, size = 18.dp)
            Box(Modifier.width(10.dp))
        } else if (icon != null) {
            ZkIcon(icon, tint = ink, size = 18.dp)
            Box(Modifier.width(8.dp))
        }
        ZkText(label, style = Zk.type.label.copy(fontSize = Zk.type.body.fontSize), color = ink)
    }
}

/** A row that lays its children out at the page margins. */
@Composable
fun ZkPageRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().padding(horizontal = ZkDimens.page), verticalAlignment = Alignment.CenterVertically, content = content)
}
