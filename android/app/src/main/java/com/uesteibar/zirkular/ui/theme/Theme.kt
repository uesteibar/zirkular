package com.uesteibar.zirkular.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle

val LocalZkColors = staticCompositionLocalOf { LightColors }
val LocalZkType = staticCompositionLocalOf { ZkType() }

/** Zirkular's theme: monochrome, light or dark with the system, Geist type. No Material. */
@Composable
fun ZkTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) DarkColors else LightColors
    val type = ZkType()
    CompositionLocalProvider(
        LocalZkColors provides colors,
        LocalZkType provides type,
        LocalIndication provides PressIndication(colors.hover),
        LocalTextSelectionColors provides TextSelectionColors(colors.t3, colors.sel),
        content = content,
    )
}

object Zk {
    val colors: ZkColors
        @Composable @ReadOnlyComposable get() = LocalZkColors.current
    val type: ZkType
        @Composable @ReadOnlyComposable get() = LocalZkType.current
}

/** A text style in the current text colour. */
@Composable
@ReadOnlyComposable
fun TextStyle.tinted(color: androidx.compose.ui.graphics.Color = Zk.colors.t1) = copy(color = color)
