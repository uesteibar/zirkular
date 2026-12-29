package com.uesteibar.zirkular.releases

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.uesteibar.zirkular.BuildConfig

/** Debug builds never ask GitHub. They can ask a local file server instead, for an APK of that server only. */
object UpdateDebug {
    private const val PREFS = "update_debug"
    private const val ADDRESS = "address"
    private const val RUNNING = "running"

    fun source(context: Context): UpdateSource? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val address = prefs.getString(ADDRESS, null)?.takeIf { it.isNotBlank() } ?: return null
        val folder = address.substringBeforeLast('/') + "/"
        return UpdateSource(address, prefs.getString(RUNNING, null) ?: BuildConfig.VERSION_NAME) { it.startsWith(folder) }
    }

    fun set(context: Context, address: String?, running: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(ADDRESS, address).putString(RUNNING, running).commit()
    }
}

/**
 * `adb shell am broadcast -a com.uesteibar.zirkular.debug.UPDATES -n <this receiver> --es address <url of android.json>`,
 * with `--es running 0.13.0` to stand in for the version that runs. The next start of the app uses them.
 */
class DebugUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        UpdateDebug.set(context, intent.getStringExtra("address"), intent.getStringExtra("running"))
}
