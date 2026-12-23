package com.uesteibar.zirkular.ui.icons

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.ui.theme.Zk
import java.util.Base64

// The shapes of an avatar, shared with the one a notification draws (push/AvatarPicture.kt).
/** An agent's corner radius, as a share of its size; a person is a circle. */
internal const val AGENT_CORNER = 0.28f
internal const val GLYPH_SHARE = 0.66f
internal const val INITIALS_SHARE = 0.38f
internal const val INITIALS_LENGTH = 2

private const val AVATAR_CACHE_ENTRIES = 64
private val decodedAvatarCache = LruCache<String, ImageBitmap>(AVATAR_CACHE_ENTRIES)

/**
 * A member's avatar, as on the web (`web/src/ui/people.tsx`): a human is a circle with their
 * custom picture or initials; an agent is a rounded-square tile with its custom picture or glyph.
 */
@Composable
fun ZkAvatar(
    member: Member,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    ZkAvatar(
        avatar = member.avatar,
        isAgent = member.isAgent,
        modifier = modifier,
        size = size,
        image = member.avatarImage,
    )
}

/**
 * Raw-fields overload for placeholders (e.g. an unknown actor) and the debug component gallery.
 * Prefer [ZkAvatar(Member, ...)] everywhere a [Member] is available.
 *
 * @param avatar initials for a human, a glyph name for an agent (the member's `avatar` field).
 * @param image the member's `avatar_image`, a `data:` URI, or null.
 */
@Composable
fun ZkAvatar(
    avatar: String,
    isAgent: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    image: String? = null,
) {
    val c = Zk.colors
    val shape = if (isAgent) RoundedCornerShape(size * AGENT_CORNER) else CircleShape
    val bitmap = remember(image) { image?.takeIf { it.isNotBlank() }?.let(::decodeAvatarBitmap) }
    if (bitmap != null) {
        Box(
            modifier
                .size(size)
                .clip(shape)
                .background(c.surface)
                .border(1.dp, c.line, shape),
            contentAlignment = Alignment.Center,
        ) {
            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        return
    }
    if (isAgent) {
        Box(modifier.size(size).clip(shape).background(c.ink), contentAlignment = Alignment.Center) {
            ZkIcon(ZkGlyphs.named(avatar), tint = c.onInk, size = size * GLYPH_SHARE)
        }
        return
    }
    Box(modifier.size(size).clip(shape).background(c.avatar), contentAlignment = Alignment.Center) {
        val fontSize = with(LocalDensity.current) { (size * INITIALS_SHARE).toSp() }
        BasicText(
            avatar.take(INITIALS_LENGTH),
            style = Zk.type.label.copy(
                color = c.t2,
                fontSize = fontSize,
                lineHeight = fontSize,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}

/** What [ZkAvatar] renders for a given member and whether its picture decoded cleanly. */
internal enum class AvatarFallback { Picture, AgentGlyph, HumanInitials }

internal fun resolveAvatarMode(isAgent: Boolean, hasDecodedPicture: Boolean): AvatarFallback = when {
    hasDecodedPicture -> AvatarFallback.Picture
    isAgent -> AvatarFallback.AgentGlyph
    else -> AvatarFallback.HumanInitials
}

internal fun decodeBase64DataUri(uri: String): ByteArray? {
    val comma = uri.indexOf(',')
    if (!uri.startsWith("data:") || comma < 0 || !uri.substring(0, comma).endsWith(";base64")) return null
    val payload = uri.substring(comma + 1)
    if (payload.isBlank()) return null
    return runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull()?.takeIf { it.isNotEmpty() }
}

internal fun decodeAvatarBitmap(uri: String): ImageBitmap? {
    synchronized(decodedAvatarCache) {
        decodedAvatarCache.get(uri)?.let { return it }
    }
    val bytes = decodeBase64DataUri(uri) ?: return null
    val bitmap = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull() ?: return null
    synchronized(decodedAvatarCache) {
        decodedAvatarCache.put(uri, bitmap)
    }
    return bitmap
}
