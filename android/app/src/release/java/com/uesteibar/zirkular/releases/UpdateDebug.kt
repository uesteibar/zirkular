package com.uesteibar.zirkular.releases

import android.content.Context

/** Release builds ask this repository's releases alone. */
object UpdateDebug {
    @Suppress("UNUSED_PARAMETER")
    fun source(context: Context): UpdateSource? = null
}
