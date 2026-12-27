package com.uesteibar.zirkular.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Zirkular's monochrome palette. Light mirrors the web tokens (web/src/styles/app.css);
 * dark takes the same steps from a near-black neutral.
 */
@Immutable
data class ZkColors(
    /** Page background. */
    val bg: Color,
    /** Floating controls: the pill, round buttons, popovers, the active tab. */
    val surface: Color,
    /** Sheets and picker cards. */
    val sheet: Color,
    /** Pressed rows and controls. */
    val hover: Color,
    /** Selected rows, the active pill tab, filled fields. */
    val sel: Color,
    /** Chip trays and other quiet fills. */
    val wash: Color,
    /** Hairlines between groups. */
    val line: Color,
    /** Field and control outlines. */
    val line2: Color,
    val t1: Color,
    val t2: Color,
    val t3: Color,
    val t4: Color,
    /** The strongest fill (primary buttons, agent tiles), with [onInk] on it. */
    val ink: Color,
    val onInk: Color,
    /** Human avatar tile. */
    val avatar: Color,
    /** What dims the page under a sheet. */
    val scrim: Color,
    /** Shadow under floating surfaces. */
    val shadow: Color,
    /** Edge drawn on floating surfaces where a shadow does not read (dark). */
    val edge: Color,
    /** A day glass's liquid at one open issue; it moves linearly to [glassFull] as the day fills. */
    val glassEmpty: Color,
    /** A full day glass's liquid (ten or more open issues). */
    val glassFull: Color,
    /** The blue of a due date that comes from words: behind the words, behind the chip, its text and its lines. */
    val dueWash: Color,
    val dueFill: Color,
    val dueInk: Color,
    val dueLine: Color,
    val isDark: Boolean,
)

val LightColors = ZkColors(
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    sheet = Color(0xFFFAFAFB),
    hover = Color(0xFFF2F2F4),
    sel = Color(0xFFEAEAED),
    wash = Color(0xFFF2F2F4),
    line = Color(0xFFECECEF),
    line2 = Color(0xFFDFDFE3),
    t1 = Color(0xFF18181B),
    t2 = Color(0xFF3F3F46),
    t3 = Color(0xFF6B6B74),
    t4 = Color(0xFFA1A1AA),
    ink = Color(0xFF27272A),
    onInk = Color(0xFFFFFFFF),
    avatar = Color(0xFFE6E6EA),
    scrim = Color(0x33000000),
    shadow = Color(0x2918181B),
    edge = Color(0x00000000),
    glassEmpty = Color(0xFFF4F4F6),
    glassFull = Color(0xFF92929C),
    dueWash = Color(0xFFD6E4FF),
    dueFill = Color(0xFFE6EFFF),
    dueInk = Color(0xFF1D4ED8),
    dueLine = Color(0xFF3B74F0),
    isDark = false,
)

val DarkColors = ZkColors(
    bg = Color(0xFF0E0E10),
    surface = Color(0xFF1B1B1E),
    sheet = Color(0xFF151517),
    hover = Color(0xFF1F1F23),
    sel = Color(0xFF29292E),
    wash = Color(0xFF1A1A1D),
    line = Color(0xFF212125),
    line2 = Color(0xFF2E2E33),
    t1 = Color(0xFFEDEDEF),
    t2 = Color(0xFFC6C6CC),
    t3 = Color(0xFF8E8E98),
    t4 = Color(0xFF5E5E67),
    ink = Color(0xFFE4E4E7),
    onInk = Color(0xFF18181B),
    avatar = Color(0xFF2E2E33),
    scrim = Color(0x8C000000),
    shadow = Color(0x99000000),
    edge = Color(0x14FFFFFF),
    glassEmpty = Color(0xFF26262A),
    glassFull = Color(0xFF5E5E67),
    dueWash = Color(0xFF233A6B),
    dueFill = Color(0xFF1C2C4E),
    dueInk = Color(0xFFA9C4FF),
    dueLine = Color(0xFF5C8DF5),
    isDark = true,
)
