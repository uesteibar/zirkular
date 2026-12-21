package com.uesteibar.zirkular.ui.push

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.push.PushSection
import com.uesteibar.zirkular.push.playServicesAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What the phone's own push looks like, and how to change it. One place for the card and the section. */
class PushPhone(
    val section: PushSection,
    val busy: Boolean,
    /** On asks the system for the notification permission first (Android 13+), then registers. */
    val turn: (Boolean) -> Unit,
    val openSystemSettings: () -> Unit,
)

fun notificationsPermitted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

fun appNotificationSettings(context: Context): Intent =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

@Composable
fun rememberPushPhone(onProblem: (String) -> Unit, onSettled: () -> Unit = {}): PushPhone {
    val context = LocalContext.current
    val push = (context.applicationContext as ZirkularApp).push
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(notificationsPermitted(context)) }
    var playServices by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        granted = notificationsPermitted(context)
        playServices = playServicesAvailable(context)
        // Allowing it again in the system settings clears the refusal.
        if (granted && push.store.permissionRefused()) push.store.setPermissionRefused(false)
        refused = push.store.permissionRefused()
        enabled = push.registrar.enabled()
    }

    suspend fun turnOn() {
        busy = true
        try {
            push.registrar.turnOn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onProblem(e.message ?: COULD_NOT_TURN_ON)
        } finally {
            refresh()
            busy = false
            onSettled()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        scope.launch {
            push.store.setPermissionRefused(!ok)
            if (ok) turnOn() else { refresh(); onSettled() }
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { refresh() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val section = PushSection.of(push.config, playServices, granted, refused, enabled)
    return PushPhone(
        section = section,
        busy = busy,
        turn = { on ->
            if (!on) {
                scope.launch {
                    busy = true
                    try {
                        push.registrar.turnOff()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onProblem(e.message ?: COULD_NOT_TURN_OFF)
                    } finally {
                        refresh()
                        busy = false
                    }
                }
            } else if (granted) {
                scope.launch { turnOn() }
            } else {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        openSystemSettings = { context.startActivity(appNotificationSettings(context)) },
    )
}

private const val COULD_NOT_TURN_ON = "Could not turn notifications on"
private const val COULD_NOT_TURN_OFF = "Could not turn notifications off"
