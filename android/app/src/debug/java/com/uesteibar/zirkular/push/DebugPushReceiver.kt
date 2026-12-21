package com.uesteibar.zirkular.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.uesteibar.zirkular.ZirkularApp
import kotlinx.coroutines.runBlocking

/**
 * Debug builds only. Stands in for Firebase when trying push on an emulator:
 * `adb shell am broadcast -a com.uesteibar.zirkular.debug.PUSH_TOKEN --es token fake-token -n <this receiver>`
 * sets the token, and `-a …PUSH_DELIVER --es p <base64url body>` hands a sealed body to the same handler FCM uses.
 */
class DebugPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as ZirkularApp
        when (intent.action) {
            ACTION_TOKEN -> PushDebug.setTokenOverride(context, intent.getStringExtra(EXTRA_TOKEN))
            ACTION_DELIVER -> runBlocking { app.push.handler.handle(intent.getStringExtra(PushMessagingService.DATA_KEY)) }
        }
    }

    companion object {
        const val ACTION_TOKEN = "com.uesteibar.zirkular.debug.PUSH_TOKEN"
        const val ACTION_DELIVER = "com.uesteibar.zirkular.debug.PUSH_DELIVER"
        const val EXTRA_TOKEN = "token"
    }
}
