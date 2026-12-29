package com.uesteibar.zirkular.ui.releases

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.uesteibar.zirkular.releases.AppUpdates
import com.uesteibar.zirkular.releases.Download
import com.uesteibar.zirkular.releases.UpdateFile
import com.uesteibar.zirkular.releases.UpdateProblem
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.io.File

private const val NOT_ALLOWED = "Android does not let Zirkular install updates yet. Allow it to install this one."
private const val NO_INSTALLER = "This phone has no installer to open the update with."
private const val PROBLEM_LINES = 4

private val UpdateProblem.words: String
    get() = when (this) {
        UpdateProblem.Unreachable -> "The update could not be downloaded. Try again, or get it from the release page."
        UpdateProblem.Wrong -> "The download is not the file that was published, so it was removed. Try again, or get it from the release page."
    }

/** The newer version to tell of, and whether its sheet is open. */
class UpdateOffer(val file: UpdateFile?, private val openFor: MutableState<String?>) {
    // By version, so that a sheet left open over one update does not come back for the next.
    val isOpen: Boolean get() = file != null && openFor.value == file.version

    fun open() {
        openFor.value = file?.version
    }

    fun close() {
        openFor.value = null
    }
}

@Composable
fun rememberUpdateOffer(updates: AppUpdates): UpdateOffer {
    val file by updates.offer.collectAsStateWithLifecycle()
    return UpdateOffer(file, rememberSaveable { mutableStateOf(null) })
}

/** The menu's way to the sheet; nothing without a newer version. */
@Composable
fun UpdateRow(offer: UpdateOffer, onPick: () -> Unit) {
    val file = offer.file ?: return
    ZkMenuRow(ZkIcons.CircleArrowUp, "Update to ${file.version}", dot = true, onClick = {
        onPick()
        offer.open()
    })
}

/** The newer version, with what it brings: downloads it, and opens the system's installer. */
@Composable
fun UpdateSheet(updates: AppUpdates, offer: UpdateOffer) {
    // The last one stays on the sheet while it slides away.
    var shown by remember { mutableStateOf(offer.file) }
    if (offer.file != null) shown = offer.file
    val file = shown ?: return
    val download by updates.download.collectAsStateWithLifecycle()
    val install = rememberInstall(updates, download)
    val close = {
        install.forget()
        offer.close()
    }
    ZkActionSheet(
        visible = offer.isOpen,
        onDismiss = close,
        title = "Zirkular ${file.version} is out",
        footer = {
            Column(Modifier.padding(start = ZkDimens.page, end = ZkDimens.page, top = 12.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
                UpdateFooter(download, install, file) {
                    updates.hide(file.version)
                    close()
                }
            }
        },
    ) { ReleaseNotes(file.releases, named = file.releases.size > 1) }
}

/** Where the update is, and what can be done now. */
@Composable
private fun UpdateFooter(download: Download, install: Install, file: UpdateFile, onHide: () -> Unit) {
    val uri = LocalUriHandler.current
    val wide = Modifier.fillMaxWidth()
    val problem = (download as? Download.Failed)?.problem?.words ?: install.problem
    if (problem != null) ZkText(problem, Modifier.padding(bottom = 8.dp), style = Zk.type.secondary, maxLines = PROBLEM_LINES)
    when (download) {
        is Download.Running -> {
            Progress(download.share)
            ZkButton("Cancel", install.cancel, wide, kind = ZkButtonKind.Text)
        }
        is Download.Failed -> {
            ZkButton("Try again", install.start, wide)
            ZkButton("Open the release page", { runCatching { uri.openUri(file.page) } }, wide, kind = ZkButtonKind.Text)
        }
        Download.Idle, is Download.Ready -> {
            ZkButton(if (download == Download.Idle) "Get the update" else "Install", install.start, wide)
            ZkButton("Hide this version", onHide, wide, kind = ZkButtonKind.Text)
        }
    }
}

@Composable
private fun Progress(share: Float) = Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
    val c = Zk.colors
    ZkText("Downloading… ${(share * 100).toInt()}%", style = Zk.type.secondary, color = c.t3)
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.line2)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(share).clip(CircleShape).background(c.ink))
    }
}

private class Install(
    /** Why the installer did not open. */
    val problem: String?,
    /** Downloads the update if it is not there, then opens the installer on it. */
    val start: () -> Unit,
    val cancel: () -> Unit,
    /** The sheet closed: a download goes on, and opens nothing when it is done. */
    val forget: () -> Unit,
)

/**
 * Android asks before it installs, and lets an app open its installer only when the reader allowed that in the system
 * settings: this goes there first, and goes on when they come back. Allowing it can end the app, so what it waits for
 * is saved, and the download is found again.
 */
@Composable
private fun rememberInstall(updates: AppUpdates, download: Download): Install {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var wanted by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val start = {
        problem = null
        wanted = true
        updates.get()
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) start() else problem = NOT_ALLOWED
    }
    LaunchedEffect(wanted, download, lifecycle) {
        // As it is now: [download] may still be the one before this tap.
        val apk = (updates.download.value as? Download.Ready)?.apk?.takeIf { wanted } ?: return@LaunchedEffect
        lifecycle.withResumed {
            wanted = false
            try {
                if (context.packageManager.canRequestPackageInstalls()) context.startActivity(installing(context, apk)) else settings.launch(allowing(context))
            } catch (_: ActivityNotFoundException) {
                problem = NO_INSTALLER
            }
        }
    }
    return Install(
        problem = problem,
        start = start,
        cancel = {
            wanted = false
            updates.cancel()
        },
        forget = {
            wanted = false
            problem = null
            updates.forgetFailure()
        },
    )
}

private const val APK_TYPE = "application/vnd.android.package-archive"

/** The system's installer, which asks the reader. It may read this one file. */
private fun installing(context: Context, apk: File): Intent = Intent(Intent.ACTION_VIEW)
    .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.updates", apk), APK_TYPE)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

private fun allowing(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
