package com.uesteibar.zirkular.ui.members

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Device
import com.uesteibar.zirkular.api.PairingCode
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.delay

private const val DEVICE_POLL_MS = 3_000L

/**
 * "Connect another phone" bottom sheet: requests `POST /api/devices/pairing-codes`, displays the
 * QR code, monospace fallback code and countdown, and polls `GET /api/devices` until the new phone joins
 * (matching `web/src/views/PhoneSheet.tsx` and `04-profile-connect-phone-dark.png`).
 */
@Composable
internal fun ConnectPhoneSheet(
    visible: Boolean,
    credentials: Credentials,
    api: ZirkularApi,
    devices: List<Device>?,
    writeRefusedReason: String?,
    onPollDevices: suspend () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var savedCode by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var savedUrl by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var savedExpiresAt by rememberSaveable(visible) { mutableLongStateOf(0L) }
    val pairing = if (savedCode != null && savedUrl != null) {
        PairingCode(savedCode!!, savedExpiresAt, savedUrl!!)
    } else {
        null
    }
    var problem by remember(visible) { mutableStateOf<String?>(null) }
    var attempt by rememberSaveable(visible) { mutableIntStateOf(0) }
    var fetchedAttempt by rememberSaveable(visible) { mutableIntStateOf(-1) }
    var knownIds by rememberSaveable(visible) { mutableStateOf<ArrayList<String>?>(null) }

    if (visible && devices != null && knownIds == null) {
        knownIds = ArrayList(devices.map { it.id })
    }
    val joined = if (visible && knownIds != null) {
        devices?.firstOrNull { it.id !in knownIds!! }
    } else {
        null
    }

    LaunchedEffect(visible, attempt) {
        if (!visible) return@LaunchedEffect
        if (writeRefusedReason != null) return@LaunchedEffect
        if (fetchedAttempt == attempt && savedCode != null) return@LaunchedEffect
        savedCode = null
        savedUrl = null
        problem = null
        runCatching { api.createPairingCode(credentials) }
            .onSuccess {
                savedCode = it.code
                savedUrl = it.url
                savedExpiresAt = it.expiresAt
                fetchedAttempt = attempt
            }
            .onFailure { problem = it.message ?: "Could not create a code" }
    }

    LaunchedEffect(visible, joined?.id) {
        if (!visible || joined != null) return@LaunchedEffect
        while (true) {
            delay(DEVICE_POLL_MS)
            onPollDevices()
        }
    }

    val now = rememberClockMillis(1_000L)
    val timer = pairing?.let { countdown(it.expiresAt, now) }
    val expired = timer?.expired == true

    MemberBottomSheet(
        visible = visible,
        title = "Connect another phone",
        onDismiss = onDismiss,
    ) {
        val c = Zk.colors
        when {
            joined != null -> {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(76.dp).clip(CircleShape).background(c.wash),
                        contentAlignment = Alignment.Center,
                    ) {
                        ZkIcon(ZkIcons.Smartphone, tint = c.t1, size = 32.dp)
                    }
                    Spacer(Modifier.height(14.dp))
                    ZkText("${joined.name} is connected", style = Zk.type.headline, align = TextAlign.Center, maxLines = 2)
                    Spacer(Modifier.height(6.dp))
                    ZkText(
                        "It signs in as you until you revoke it.",
                        style = Zk.type.secondary,
                        color = c.t3,
                        align = TextAlign.Center,
                        maxLines = 2,
                    )
                    Spacer(Modifier.height(20.dp))
                    ZkButton("Done", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
                }
            }
            writeRefusedReason != null && pairing == null -> {
                ZkWriteDisabledNote(writeRefusedReason)
            }
            problem != null -> {
                ZkText(problem!!, style = Zk.type.body, color = c.t2, maxLines = 4)
                Spacer(Modifier.height(16.dp))
                ZkButton(
                    label = "Try again",
                    onClick = { attempt++ },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = writeRefusedReason == null,
                )
            }
            else -> {
                ZkText(
                    text = "Scan this with the Zirkular app on the other phone. It signs in as you, with a token of its own.",
                    style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                    color = c.t2,
                    maxLines = 4,
                )
                Spacer(Modifier.height(14.dp))

                // Crisp black-on-white QR card (scans reliably in dark mode too).
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val qrShape = RoundedCornerShape(16.dp)
                    val qrBitmap = remember(pairing?.url) {
                        pairing?.url?.let { runCatching { qrImageBitmap(it, pixels = 512) }.getOrNull() }
                    }
                    Box(
                        Modifier
                            .size(204.dp)
                            .clip(qrShape)
                            .background(Color.White)
                            .border(1.dp, c.line2, qrShape)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap,
                                contentDescription = "Pairing QR code",
                                modifier = Modifier.size(188.dp).alpha(if (expired) 0.18f else 1f),
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None,
                            )
                        } else {
                            ZkSpinner(color = Color(0xFF27272A), size = 24.dp)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                ZkText("Or type the code", style = Zk.type.secondary, color = c.t3)
                Spacer(Modifier.height(6.dp))

                val codeText = pairing?.code ?: "···-···"
                val serverDisplay = pairing?.let { serverOfPairingUrl(it.url, credentials.server) } ?: credentials.server
                CodeBox(
                    off = expired,
                    trailing = {
                        PillActionButton(
                            label = "Copy",
                            icon = ZkIcons.Copy,
                            small = true,
                            enabled = pairing != null && !expired,
                            onClick = {
                                val ok = copyToClipboard(context, "Pairing code", codeText)
                                onToast(if (ok) "Code copied" else "Copy failed")
                            },
                        )
                    },
                ) {
                    ZkText(
                        text = codeText,
                        style = Zk.type.mono.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp),
                        color = c.t1,
                    )
                    Spacer(Modifier.height(2.dp))
                    ZkText(serverDisplay, style = Zk.type.caption, color = c.t3)
                }

                if (expired) {
                    Spacer(Modifier.height(12.dp))
                    if (writeRefusedReason != null) {
                        ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 8.dp))
                    }
                    ZkButton(
                        label = "New code",
                        onClick = { attempt++ },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = writeRefusedReason == null,
                    )
                }

                WaitingStatusRow(
                    text = when {
                        expired -> "Code expired"
                        timer != null -> "Code expires in ${timer.text}"
                        else -> "Getting a code"
                    },
                    pulsing = !expired,
                )
            }
        }
    }
}
