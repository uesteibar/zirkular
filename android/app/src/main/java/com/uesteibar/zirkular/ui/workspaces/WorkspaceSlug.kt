package com.uesteibar.zirkular.ui.workspaces

import java.text.Normalizer

/* The rules for a workspace's address, told before it is sent: the server's (src/workspace.rs). */

private const val SLUG_MIN = 2
private const val SLUG_MAX = 32
private const val HYPHEN = '-'
private val SLUG = Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?")
private val NOT_IN_A_SLUG = Regex("[^a-z0-9]+")
private val ACCENTS = Regex("\\p{Mn}+")
// Held to android/parity/reserved-slugs.json, as the server's list and the web's are.
private val RESERVED = setOf("api", "assets", "connect", "demo", "icons", "invite", "login", "mcp", "signup", "start")

/** What an address can hold of [text], as it is typed: a hyphen at the end may still be an inner one. */
fun cleanSlug(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()
        .replace(NOT_IN_A_SLUG, HYPHEN.toString()).trimStart(HYPHEN).take(SLUG_MAX)

/** The address offered for a workspace called [name]. */
fun suggestSlug(name: String): String = cleanSlug(name).trimEnd(HYPHEN)

/** Why the server would refuse [slug], or null. */
fun slugProblem(slug: String): String? = when {
    slug.length !in SLUG_MIN..SLUG_MAX || !SLUG.matches(slug) ->
        "$SLUG_MIN to $SLUG_MAX lowercase letters, digits and inner hyphens"
    slug in RESERVED -> "“$slug” is an address Zirkular uses itself"
    else -> null
}
