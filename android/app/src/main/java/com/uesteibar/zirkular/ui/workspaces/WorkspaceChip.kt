package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.decodeAvatarBitmap
import com.uesteibar.zirkular.ui.theme.Zk
import java.util.Locale

/** The greys that tell one workspace from the next, in the order of the member's list. */
const val WORKSPACE_SHADES = 3

private const val CORNER = 0.26f
private const val LETTER = 0.54f

private val PICTURE_EDGE = Color(0x1F18181B)

/** The letter that stands for a workspace, on its chip and in its app-icon shortcut. */
fun workspaceInitial(name: String): String {
    val text = name.trim()
    if (text.isEmpty()) return ""
    return text.substring(0, text.offsetByCodePoints(0, 1)).uppercase(Locale.ROOT)
}

/** A workspace's picture, or the initial of its name on its own grey; [at] is its place in the member's list. */
@Composable
fun WorkspaceChip(workspace: Workspace, at: Int, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val c = Zk.colors
    val picture = workspace.avatarImage
    val bitmap = remember(picture) { picture?.let(::decodeAvatarBitmap) }
    if (bitmap != null) {
        val shape = RoundedCornerShape(size * CORNER)
        Box(
            modifier
                .size(size)
                .clip(shape)
                // White behind a transparent picture, and a hairline so that a white one keeps its edge.
                .background(Color.White)
                .clearAndSetSemantics {},
        ) {
            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().border(1.dp, PICTURE_EDGE, shape))
        }
        return
    }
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
            workspaceInitial(workspace.name),
            style = Zk.type.caption.copy(fontSize = letterSize, lineHeight = letterSize, fontWeight = FontWeight.SemiBold),
            color = letter,
        )
    }
}
