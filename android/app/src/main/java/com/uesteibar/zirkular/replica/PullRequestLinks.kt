package com.uesteibar.zirkular.replica

import java.util.Locale

/*
 * Pull request links, spelled as the server spells them (web/src/views/pullRequests/links.ts). The server decides;
 * this copy lets a link show at once and tells a bad paste apart before anything is sent.
 */

const val MAX_PULL_REQUESTS = 10
const val NOT_A_PULL_REQUEST = "That is not a pull request link"
const val ALREADY_LINKED = "Already linked"
const val TOO_MANY_PULL_REQUESTS = "An issue links at most $MAX_PULL_REQUESTS pull requests"

private const val MAX_URL_CHARS = 500
private const val GITHUB_HOST = "github.com"
private val SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)
private val WHITESPACE = Regex("\\s")
private val HOST_CHARS = Regex("^[a-z0-9.-]+$")
private val NUMBER = Regex("^\\d+$")

/** The canonical spelling of a pull request link, or null when it is not one. */
fun normalizePullRequest(input: String): String? {
    val text = input.trim()
    if (text.isEmpty() || text.codePointCount(0, text.length) > MAX_URL_CHARS || WHITESPACE.containsMatchIn(text)) return null
    val scheme = SCHEME.find(text) ?: return null
    val https = scheme.groupValues[1].lowercase(Locale.ROOT) == "https"
    val rest = text.substring(scheme.value.length).substringBefore('#')
    val beforeQuery = rest.substringBefore('?')
    val query = if ('?' in rest) rest.substringAfter('?') else ""
    val slash = beforeQuery.indexOf('/')
    val authority = if (slash < 0) beforeQuery else beforeQuery.substring(0, slash)
    val path = (if (slash < 0) "" else beforeQuery.substring(slash)).trimEnd('/')
    if (authority.isEmpty() || '@' in authority) return null
    val host = authority.lowercase(Locale.ROOT)
    if (!HOST_CHARS.matches(host.substringBefore(':')) || path.isEmpty()) return null
    if (host == GITHUB_HOST || host == "www.$GITHUB_HOST") {
        val parts = path.split('/')
        val owner = parts.getOrNull(1).orEmpty()
        val repo = parts.getOrNull(2).orEmpty()
        val number = parts.getOrNull(4).orEmpty()
        return if (owner.isNotEmpty() && repo.isNotEmpty() && parts.getOrNull(3) == "pull" && NUMBER.matches(number)) {
            "https://$GITHUB_HOST/$owner/$repo/pull/$number"
        } else {
            null
        }
    }
    return "${if (https) "https" else "http"}://$host$path${if (query.isNotEmpty()) "?$query" else ""}"
}

/** The line for the paste row when [raw] will not go in next to the [linked] links, or null when it will. */
fun pullRequestProblem(linked: List<String>, raw: String): String? {
    val url = normalizePullRequest(raw) ?: return NOT_A_PULL_REQUEST
    if (url in linked) return ALREADY_LINKED
    if (linked.size + 1 > MAX_PULL_REQUESTS) return TOO_MANY_PULL_REQUESTS
    return null
}
