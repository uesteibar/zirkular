package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk
import java.util.Locale

/** The greys that tell one workspace from the next, in the order of the member's list. */
const val WORKSPACE_SHADES = 3

private const val CORNER = 0.26f
private const val LETTER = 0.54f

/** The letter that stands for a workspace, on its chip and in its app-icon shortcut. */
fun workspaceInitial(name: String): String {
    val text = name.trim()
    if (text.isEmpty()) return ""
    return text.substring(0, text.offsetByCodePoints(0, 1)).uppercase(Locale.ROOT)
}

/** The initial of a workspace on its own grey; [at] is its place in the member's list. */
@Composable
fun WorkspaceChip(name: String, at: Int, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val c = Zk.colors
    val (ground, letter) = when (at.coerceAtLeast(0) % WORKSPACE_SHADES) {
        0 -> c.ink to c.onInk
        1 -> c.t3 to c.bg
        else -> c.t4 to c.bg
    }
    val letterSize = with(LocalDensity.current) { (size * LETTER).toSp() }
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * CORNER))
            .background(ground)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        ZkText(
            workspaceInitial(name),
            style = Zk.type.caption.copy(fontSize = letterSize, lineHeight = letterSize, fontWeight = FontWeight.SemiBold),
            color = letter,
        )
    }
}
