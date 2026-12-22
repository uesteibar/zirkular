package com.uesteibar.zirkular.ui.connect

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.session.SignOutReason
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTextField
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.icons.ZkMark
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.delay

@Composable
fun ConnectScreen(
    sessions: SessionRepository,
    signedOutBecause: SignOutReason?,
    link: String?,
    onLinkTaken: () -> Unit,
) {
    val vm = viewModel { ConnectViewModel(sessions) }
    LaunchedEffect(link) {
        if (link != null) {
            vm.openLink(link)
            onLinkTaken()
        }
    }
    BackHandler(enabled = vm.mode == ConnectMode.Form, onBack = vm::leaveForm)
    // Keeps what was typed in the form while the scanner shows.
    val pages = rememberSaveableStateHolder()
    AnimatedContent(
        targetState = vm.mode,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
        label = "connect-mode",
    ) { mode ->
        pages.SaveableStateProvider(mode.name) {
            when (mode) {
                ConnectMode.Scan -> ScanPage(vm, signedOutBecause)
                ConnectMode.Form -> FormPage(vm)
            }
        }
    }
}

@Composable
private fun ScanPage(vm: ConnectViewModel, signedOutBecause: SignOutReason?) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Zk.colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ZkDimens.page),
    ) {
        Spacer(Modifier.height(28.dp))
        ZkMark(size = 32.dp)
        Spacer(Modifier.height(20.dp))
        ZkText("Connect to Zirkular", style = Zk.type.title)
        Spacer(Modifier.height(6.dp))
        ZkText(
            "On the web, open your profile and choose Connect a phone, then point the camera at the code.",
            style = Zk.type.secondary,
            color = Zk.colors.t3,
            maxLines = 3,
        )
        if (signedOutBecause == SignOutReason.Expired) {
            Spacer(Modifier.height(16.dp))
            Note("This phone was signed out by the server. Connect it again.")
        }
        Spacer(Modifier.height(24.dp))
        Viewfinder(vm)
        Spacer(Modifier.height(14.dp))
        Status(vm)
        Spacer(Modifier.weight(1f).height(24.dp))
        ZkButton(
            "Sign in with email instead",
            onClick = vm::showForm,
            kind = ZkButtonKind.Secondary,
            icon = ZkIcons.Mail,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
    }
}

private enum class CameraAccess { Granted, Ask, Settings, NoCamera }

@Composable
private fun Viewfinder(vm: ConnectViewModel) {
    val context = LocalContext.current
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    fun granted() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var access by remember { mutableStateOf(if (!hasCamera) CameraAccess.NoCamera else if (granted()) CameraAccess.Granted else CameraAccess.Ask) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val activity = context as? Activity
        access = when {
            ok -> CameraAccess.Granted
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true -> CameraAccess.Ask
            else -> CameraAccess.Settings
        }
    }
    LifecycleResumeEffect(Unit) {
        // Access may have been given in Settings or from the system's own prompt meanwhile.
        if ((access == CameraAccess.Ask || access == CameraAccess.Settings) && granted()) access = CameraAccess.Granted
        onPauseOrDispose { }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(ZkDimens.cardRadius))
            .background(VIEWFINDER),
        contentAlignment = Alignment.Center,
    ) {
        when (access) {
            CameraAccess.Granted -> QrScanner(
                onText = vm::onScanned,
                onUnavailable = { access = CameraAccess.NoCamera },
                modifier = Modifier.fillMaxSize(),
            )
            CameraAccess.Ask -> CameraPrompt(
                "Zirkular uses the camera only to read the code.",
                action = "Allow camera",
                onAction = { ask.launch(Manifest.permission.CAMERA) },
            )
            CameraAccess.Settings -> CameraPrompt(
                "Camera access is off for Zirkular. Turn it on in Settings, or sign in with email.",
                action = "Open Settings",
                onAction = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                },
            )
            CameraAccess.NoCamera -> CameraPrompt("This phone has no camera to use. Sign in with email instead.")
        }
        if (vm.busy) {
            Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ZkSpinner(color = Color.White)
                    Spacer(Modifier.height(12.dp))
                    ZkText("Connecting…", style = Zk.type.label, color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun CameraPrompt(message: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ZkIcon(ZkIcons.Camera, tint = Color.White, size = 28.dp)
        Spacer(Modifier.height(14.dp))
        ZkText(message, style = Zk.type.secondary, color = Color(0xFFD4D4D8), maxLines = 3, align = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            OnDarkButton(action, onAction)
        }
    }
}

/** A white pill on the dark viewfinder, whatever the theme. */
@Composable
private fun OnDarkButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZkText(label, style = Zk.type.label, color = Color(0xFF18181B))
    }
}

@Composable
private fun Status(vm: ConnectViewModel) {
    val error = vm.error
    Box(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        if (error != null) {
            Column {
                ZkText(error, style = Zk.type.secondary, color = Zk.colors.t1, maxLines = 4)
                Spacer(Modifier.height(4.dp))
                ZkButton("Scan again", onClick = vm::scanAgain, kind = ZkButtonKind.Text)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZkIcon(ZkIcons.ScanLine, tint = Zk.colors.t3, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                ZkText("Looking for a code", style = Zk.type.secondary, color = Zk.colors.t3)
            }
        }
    }
}

@Composable
private fun FormPage(vm: ConnectViewModel) {
    val signingUp = vm.signingUp
    var server by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    val ready = server.isNotBlank() && email.isNotBlank() && password.isNotEmpty() && !vm.busy && (!signingUp || name.isNotBlank())
    val submit = {
        if (ready) {
            if (signingUp) vm.signUp(server, name, email, password) else vm.login(server, email, password)
        }
    }
    LaunchedEffect(server) {
        delay(TYPING_PAUSE_MS)
        vm.lookAt(server)
    }

    Column(Modifier.fillMaxSize().background(Zk.colors.bg).imePadding()) {
        ZkTopBar(onBack = vm::leaveForm)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = ZkDimens.page),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            Column {
                ZkText(if (signingUp) "Create an account" else "Sign in", style = Zk.type.title)
                Spacer(Modifier.height(6.dp))
                ZkText(
                    if (signingUp) {
                        "You get a workspace of your own, and you use the same email and password on the web."
                    } else {
                        "Use the server address, email and password you use on the web."
                    },
                    style = Zk.type.secondary,
                    color = Zk.colors.t3,
                    maxLines = 3,
                )
            }
            ZkTextField(
                value = server,
                onValueChange = { server = it },
                label = "Server",
                placeholder = ConnectViewModel.EXAMPLE_SERVER,
                error = vm.serverError,
                enabled = !vm.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            )
            if (signingUp) {
                ZkTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name",
                    enabled = !vm.busy,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                )
            }
            ZkTextField(
                value = email,
                onValueChange = { email = it },
                label = "Email",
                placeholder = "you@example.com",
                enabled = !vm.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            )
            ZkTextField(
                value = password,
                onValueChange = { password = it },
                label = "Password",
                placeholder = if (signingUp) "At least 8 characters" else "",
                secret = true,
                enabled = !vm.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            vm.error?.let {
                ZkText(it, style = Zk.type.secondary, color = Zk.colors.t1, maxLines = 4, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            ZkButton(
                if (signingUp) "Create account" else "Sign in",
                onClick = submit,
                enabled = ready,
                busy = vm.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            if (signingUp) {
                ZkButton("Sign in to an account", onClick = { vm.showSignUp(false) }, kind = ZkButtonKind.Text, modifier = Modifier.fillMaxWidth())
            } else {
                if (vm.signupOpen) {
                    ZkButton(
                        "Create an account",
                        onClick = { vm.showSignUp(true) },
                        kind = ZkButtonKind.Secondary,
                        icon = ZkIcons.UserRound,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ZkButton("Scan a code instead", onClick = vm::showScan, kind = ZkButtonKind.Text, icon = ZkIcons.ScanLine, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Note(text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Zk.colors.wash)
            .border(1.dp, Zk.colors.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(ZkIcons.LogOut, tint = Zk.colors.t2, size = 16.dp)
        Spacer(Modifier.width(10.dp))
        ZkText(text, style = Zk.type.secondary, color = Zk.colors.t2, maxLines = 3)
    }
}

private val VIEWFINDER = Color(0xFF111113)
private const val TYPING_PAUSE_MS = 600L
