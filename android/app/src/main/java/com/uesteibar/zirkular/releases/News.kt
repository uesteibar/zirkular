package com.uesteibar.zirkular.releases

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.Serializable

/** One thing a release brings. */
@Serializable
data class Change(val title: String, val text: String)

/** An entry of `android/changelog.json`. [fixes] stands for the rest of what changed. */
@Serializable
data class Release(val version: String, val date: String, val changes: List<Change> = emptyList(), val fixes: Boolean = false)

@Serializable
private data class Changelog(val releases: List<Release>)

/** The releases of the changelog in the APK, newest first. */
fun readChangelog(text: String): List<Release> = ZkJson.decodeFromString(Changelog.serializer(), text).releases

private val VERSION = Regex("""(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")

private fun partsOf(version: String): List<Int>? = VERSION.matchEntire(version)?.groupValues?.drop(1)?.map(String::toInt)

fun isVersion(text: String): Boolean = partsOf(text) != null

/** Whether [version] comes after [than]. What is no version comes after nothing. */
fun isNewer(version: String, than: String): Boolean {
    val pairs = (partsOf(version) ?: return false).zip(partsOf(than) ?: return false)
    return pairs.firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } == true
}

@Serializable
data class NewsCard(val version: String, val title: String, val text: String)

/** What this phone has not seen of the releases. The web keeps the same rules: android/parity/whats-new.json. */
data class News(
    val card: NewsCard?,
    /** What opens: all that is new, or the newest when nothing is. */
    val list: List<Release>,
    val earlier: List<Release>,
)

/** [releases] newest first, and the newest one [seen] on this phone: null when it never kept one. */
fun newsOf(releases: List<Release>, seen: String?): News {
    val fresh = if (seen == null) releases.take(1) else releases.filter { isNewer(it.version, than = seen) }
    val list = fresh.ifEmpty { releases.take(1) }
    return News(cardOf(fresh), list, releases - list.toSet())
}

/** The newest release that changed something names the card; one with only fixes raises none. */
private fun cardOf(fresh: List<Release>): NewsCard? {
    val release = fresh.firstOrNull { it.changes.isNotEmpty() } ?: return null
    val (title, text) = release.changes.first()
    val more = fresh.sumOf { it.changes.size } - 1
    return NewsCard(release.version, title, if (more == 0) text else "and $more more change${if (more == 1) "" else "s"}")
}
