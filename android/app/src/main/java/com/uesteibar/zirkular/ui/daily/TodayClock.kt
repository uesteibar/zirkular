package com.uesteibar.zirkular.ui.daily

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId

private const val MIDNIGHT_BUFFER_MS = 100L
private const val MIN_DELAY_MS = 1_000L

/**
 * The device's current local [LocalDate]. Automatically rolls over at local midnight while the
 * screen stays open, and refreshes immediately on resume or system time/date/timezone changes.
 */
@Composable
fun rememberToday(onRollover: (previous: LocalDate, current: LocalDate) -> Unit = { _, _ -> }): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun refresh() {
        val now = LocalDate.now()
        if (now != today) {
            val prev = today
            today = now
            onRollover(prev, now)
        }
    }

    LaunchedEffect(today) {
        val zone = ZoneId.systemDefault()
        val nextMidnightMs = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val waitMs = (nextMidnightMs - System.currentTimeMillis() + MIDNIGHT_BUFFER_MS).coerceAtLeast(MIN_DELAY_MS)
        delay(waitMs)
        refresh()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(receiver, filter)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
        }
    }

    return today
}
