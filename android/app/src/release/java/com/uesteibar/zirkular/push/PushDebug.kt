package com.uesteibar.zirkular.push

import android.content.Context

/** Release builds take the token from Firebase alone. */
object PushDebug {
    @Suppress("UNUSED_PARAMETER")
    fun tokenOverride(context: Context): String? = null
}
