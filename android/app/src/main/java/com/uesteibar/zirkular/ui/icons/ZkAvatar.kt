package com.uesteibar.zirkular.ui.icons

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.theme.Zk

/**
 * A member's avatar, as on the web (web/src/ui/people.tsx): a human is a grey circle with
 * initials (or their picture), an agent an ink tile with its glyph.
 *
 * @param avatar initials for a human, a glyph name for an agent (the member's `avatar` field).
 * @param image the member's `avatar_image`, a `data:` URI, or null.
 */
@Composable
fun ZkAvatar(avatar: String, isAgent: Boolean, modifier: Modifier = Modifier, size: Dp = 28.dp, image: String? = null) {
    val c = Zk.colors
    if (isAgent) {
        Box(modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(c.ink), contentAlignment = Alignment.Center) {
            ZkIcon(ZkGlyphs.named(avatar), tint = c.onInk, size = size * 0.66f)
        }
        return
    }
    val bitmap = remember(image) { image?.let(::decodeDataUri) }
    Box(modifier.size(size).clip(CircleShape).background(c.avatar), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap, null, Modifier.size(size), contentScale = ContentScale.Crop)
        } else {
            val fontSize = with(LocalDensity.current) { (size * 0.38f).toSp() }
            BasicText(avatar.take(2), style = Zk.type.label.copy(color = c.t2, fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.SemiBold))
        }
    }
}

private fun decodeDataUri(uri: String): ImageBitmap? {
    val comma = uri.indexOf(',')
    if (!uri.startsWith("data:") || comma < 0 || !uri.substring(0, comma).endsWith(";base64")) return null
    return runCatching {
        val bytes = Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}
