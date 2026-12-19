package com.uesteibar.zirkular.gallery

import androidx.compose.runtime.Composable

/** Release builds carry no Components gallery: the menu row and its page are left out. */
object Gallery {
    const val AVAILABLE = false
}

@Composable
fun ComponentsGallery() = Unit
