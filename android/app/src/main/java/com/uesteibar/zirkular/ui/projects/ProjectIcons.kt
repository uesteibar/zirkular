package com.uesteibar.zirkular.ui.projects

import androidx.compose.ui.graphics.vector.ImageVector
import com.uesteibar.zirkular.ui.icons.ZkIcons

/*
 * The shared project icon set and search, mirroring `web/src/ui/projectIcons.ts`.
 */

/** What a project shows without an icon. It is also the first of the set. */
const val DEFAULT_PROJECT_ICON = "box"

/** The icons a shared project can wear, in the web's exact order. */
val PROJECT_ICONS: List<String> = listOf(
    "box",
    "rocket",
    "house",
    "wrench",
    "sparkles",
    "flask-conical",
    "book-open",
    "briefcase",
    "building-2",
    "calendar",
    "camera",
    "car",
    "cloud",
    "code",
    "cpu",
    "database",
    "dumbbell",
    "flag",
    "folder",
    "gamepad-2",
    "globe",
    "graduation-cap",
    "heart",
    "image",
    "key",
    "lamp",
    "landmark",
    "leaf",
    "lightbulb",
    "map",
    "megaphone",
    "music",
    "package",
    "palette",
    "pen-tool",
    "plane",
    "puzzle",
    "shield",
    "shopping-cart",
    "smartphone",
    "star",
    "sun",
    "target",
    "terminal",
    "trophy",
    "truck",
    "utensils",
    "wallet",
    "zap",
    "bike",
    "coffee",
    "paw-print",
    "shirt",
    "sofa",
    "tree-pine",
    "wifi",
)

/** Words people may type to find an icon, besides its name. */
val PROJECT_ICON_ALIASES: Map<String, String> = mapOf(
    "house" to "home",
    "briefcase" to "work job business",
    "building-2" to "office company",
    "flask-conical" to "lab science research",
    "landmark" to "bank money admin",
    "sparkles" to "ai magic new",
    "wrench" to "tools fix repair garage",
    "car" to "vehicle auto",
    "truck" to "delivery transport",
    "shield" to "security safe",
    "wallet" to "money budget finance",
    "shopping-cart" to "shop buy",
    "utensils" to "food kitchen cook",
    "coffee" to "cafe drink",
    "map" to "travel places",
    "plane" to "travel trip flight",
    "folder" to "files documents",
    "code" to "dev software",
    "terminal" to "cli shell dev",
    "cpu" to "hardware chip",
    "database" to "data storage",
    "smartphone" to "mobile phone app",
    "image" to "photo picture",
    "camera" to "photo",
    "palette" to "design art color",
    "pen-tool" to "design draw",
    "lightbulb" to "idea",
    "megaphone" to "marketing announce",
    "target" to "goal focus",
    "flag" to "milestone",
    "trophy" to "win goal",
    "star" to "favorite",
    "tree-pine" to "garden nature outdoors",
    "leaf" to "garden nature plant",
    "sun" to "energy solar weather",
    "zap" to "power electric fast",
    "dumbbell" to "gym fitness sport",
    "bike" to "cycling sport",
    "paw-print" to "pet animal dog cat",
    "shirt" to "clothes",
    "sofa" to "furniture living",
    "wifi" to "network internet",
    "globe" to "web world site",
    "book-open" to "docs reading learn",
    "graduation-cap" to "school study learn",
    "heart" to "health family love",
    "music" to "audio sound",
    "lamp" to "light home",
    "key" to "access password",
    "puzzle" to "plugin extension",
    "package" to "box shipping release",
    "calendar" to "plan schedule date",
    "gamepad" to "game play",
    "gamepad-2" to "game play",
)

private val WHITESPACE = Regex("\\s+")
private val ICONS_BY_NAME: Map<String, ImageVector> by lazy { ZkIcons.all.toMap() }

/** The name with spaces, as people read it. */
fun iconLabel(name: String): String = name.replace('-', ' ')

/** The icons whose name or aliases hold every word of [query], in set order. */
fun findProjectIcons(query: String): List<String> {
    val words = query.lowercase().trim().split(WHITESPACE).filter { it.isNotEmpty() }
    if (words.isEmpty()) return PROJECT_ICONS
    return PROJECT_ICONS.filter { name ->
        val hay = "${iconLabel(name)} ${PROJECT_ICON_ALIASES[name].orEmpty()}"
        words.all { w -> w in hay }
    }
}

/** Resolves a project icon wire name to its [ImageVector], defaulting to [ZkIcons.Box]. */
fun projectIconVector(name: String?): ImageVector =
    if (name.isNullOrEmpty()) ZkIcons.Box else ICONS_BY_NAME[name] ?: ZkIcons.Box
