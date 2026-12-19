package com.uesteibar.zirkular.connect

import android.os.Build

/** The platform this app tells the server it is. */
const val PLATFORM = "android"

private const val FALLBACK_NAME = "Android phone"

/**
 * How the device is listed on the web profile, from `Build.MANUFACTURER` and `Build.MODEL`:
 * the model alone when it already says the maker or the maker is Google ("Pixel 10 Pro"),
 * otherwise "Maker model" ("Samsung SM-S928B").
 */
fun deviceName(manufacturer: String, model: String): String {
    val maker = manufacturer.trim().replaceFirstChar { it.titlecase() }
    val name = model.trim()
    return when {
        name.isEmpty() && maker.isEmpty() -> FALLBACK_NAME
        name.isEmpty() -> maker
        maker.isEmpty() || maker.equals("Google", ignoreCase = true) -> name
        name.startsWith(maker, ignoreCase = true) -> name
        else -> "$maker $name"
    }
}

/** This phone's name. */
fun thisDeviceName(): String = deviceName(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
