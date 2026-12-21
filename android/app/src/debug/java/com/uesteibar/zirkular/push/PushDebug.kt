package com.uesteibar.zirkular.push

import android.content.Context

/** Debug builds can stand in for Firebase's token, so push can be tried against a scratch server with no real FCM. */
object PushDebug {
    private const val PREFS = "push_debug"
    private const val TOKEN = "token"

    fun tokenOverride(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN, null)?.takeIf { it.isNotBlank() }

    fun setTokenOverride(context: Context, token: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TOKEN, token).apply()
    }
}
