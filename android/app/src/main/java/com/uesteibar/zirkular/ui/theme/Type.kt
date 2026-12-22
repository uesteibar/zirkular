package com.uesteibar.zirkular.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.R

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: FontWeight) =
    Font(res, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

/** Geist and Geist Mono (OFL), one variable file each. */
val Geist = FontFamily(
    variable(R.font.geist, FontWeight.Normal),
    variable(R.font.geist, FontWeight.Medium),
    variable(R.font.geist, FontWeight.SemiBold),
    variable(R.font.geist, FontWeight.Bold),
)

val GeistMono = FontFamily(
    variable(R.font.geist_mono, FontWeight.Normal),
    variable(R.font.geist_mono, FontWeight.Medium),
)

private val centered = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun style(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0, family: FontFamily = Geist) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
    lineHeightStyle = centered,
)

/** The font feature for digits of one width: times in a column, and digits that change in place. */
const val TABULAR = "tnum"

/** The type scale, measured against Linear Android: rows and menus read at 16, secondary text at 13, page titles at 24. */
@Immutable
data class ZkType(
    /** Page title, top left. */
    val title: TextStyle = style(24, 30, FontWeight.SemiBold, -0.012),
    /** A sheet's title field and other big inputs. */
    val headline: TextStyle = style(20, 26, FontWeight.SemiBold, -0.008),
    /** A picker's title. */
    val heading: TextStyle = style(17, 22, FontWeight.SemiBold, -0.004),
    /** Rows, menu items, fields. */
    val body: TextStyle = style(16, 22, FontWeight.Normal),
    /** The same, for the one thing that is chosen or named. */
    val bodyStrong: TextStyle = style(16, 22, FontWeight.Medium),
    /** Tabs, chips, buttons. */
    val label: TextStyle = style(15, 20, FontWeight.Medium),
    /** Section headers, keys above titles, hints. */
    val secondary: TextStyle = style(13, 18, FontWeight.Normal),
    /** Micro text. */
    val caption: TextStyle = style(12, 16, FontWeight.Normal),
    /** Issue keys, codes, URLs. */
    val mono: TextStyle = style(13, 18, FontWeight.Normal, family = GeistMono),
)
