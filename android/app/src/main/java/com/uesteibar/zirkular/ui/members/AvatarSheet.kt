package com.uesteibar.zirkular.ui.members

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Bottom sheet for the signed-in user to choose, take, or remove their profile picture
 * (matching `web/src/views/AvatarPicker.tsx` and the approved ZIR-88 demo).
 */
@Composable
internal fun AvatarSheet(
    visible: Boolean,
    member: Member,
    busy: Boolean,
    writeRefusedReason: String?,
    onDismiss: () -> Unit,
    onImageEncoded: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val hasPicture = !member.avatarImage.isNullOrBlank()
    PictureSheet(
        visible = visible,
        title = "Your picture",
        line = if (hasPicture) "Everyone sees this picture." else "Without a picture, people see your initials.",
        hasPicture = hasPicture,
        busy = busy,
        writeRefusedReason = writeRefusedReason,
        onDismiss = onDismiss,
        onImageEncoded = onImageEncoded,
        onRemove = onRemove,
    ) {
        ZkAvatar(member, size = 76.dp)
    }
}

/** The sheet that sets a picture, a member's or a workspace's: [preview] is what it looks like now, [line] what it says of it. */
@Composable
internal fun PictureSheet(
    visible: Boolean,
    title: String,
    line: String,
    hasPicture: Boolean,
    busy: Boolean,
    writeRefusedReason: String?,
    onDismiss: () -> Unit,
    onImageEncoded: (String) -> Unit,
    onRemove: () -> Unit,
    preview: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var encoding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(visible) {
        if (visible) error = null
    }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        encoding = true
        error = null
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) { squareImageFromUri(context.contentResolver, uri) }
            }
            encoding = false
            result.onSuccess { dataUri ->
                onDismiss()
                onImageEncoded(dataUri)
            }.onFailure { e ->
                error = (e as? PictureException)?.message ?: "Could not use that picture."
            }
        }
    }

    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap == null) return@rememberLauncherForActivityResult
        encoding = true
        error = null
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) { squareImageFromBitmap(bitmap) }
            }
            encoding = false
            result.onSuccess { dataUri ->
                onDismiss()
                onImageEncoded(dataUri)
            }.onFailure { e ->
                error = (e as? PictureException)?.message ?: "Could not use that picture."
            }
        }
    }

    val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            takePhoto.launch(null)
        } else {
            error = "Camera permission is needed to take a photo."
        }
    }

    val canWrite = writeRefusedReason == null && !busy && !encoding

    MemberBottomSheet(
        visible = visible,
        title = title,
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.alpha(if (busy || encoding) 0.45f else 1f)) {
                preview()
            }
            Spacer(Modifier.height(10.dp))
            ZkText(
                text = line,
                style = Zk.type.secondary,
                color = Zk.colors.t3,
            )
        }

        if (writeRefusedReason != null) {
            ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 10.dp))
        }

        if (error != null) {
            ZkText(
                text = error!!,
                modifier = Modifier.padding(bottom = 10.dp),
                style = Zk.type.secondary,
                color = Zk.colors.t1,
                maxLines = 3,
            )
        }

        AvatarSheetOption(
            icon = ZkIcons.Image,
            label = "Choose from library",
            enabled = canWrite,
            onClick = {
                error = null
                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
        AvatarSheetOption(
            icon = ZkIcons.Camera,
            label = "Take a photo",
            enabled = canWrite,
            onClick = {
                error = null
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (granted) {
                    takePhoto.launch(null)
                } else {
                    requestCamera.launch(Manifest.permission.CAMERA)
                }
            },
        )
        if (hasPicture) {
            AvatarSheetOption(
                icon = ZkIcons.Trash2,
                label = "Remove picture",
                enabled = canWrite,
                onClick = {
                    onDismiss()
                    onRemove()
                },
            )
        }
    }
}

@Composable
private fun AvatarSheetOption(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(icon, tint = c.t2, size = 19.dp)
        Spacer(Modifier.width(13.dp))
        ZkText(label, style = Zk.type.body)
    }
}
