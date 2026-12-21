package com.uesteibar.zirkular.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.uesteibar.zirkular.ui.lists.ALL_SCOPE
import com.uesteibar.zirkular.ui.lists.MY_SCOPE
import com.uesteibar.zirkular.ui.lists.ProjectLayout
import kotlinx.coroutines.flow.first

private const val LAYOUT_PREFIX = "layout:"
private const val MY_KEY = "${LAYOUT_PREFIX}my"
private const val ALL_KEY = "${LAYOUT_PREFIX}all"
private const val PROJECT_PREFIX = "${LAYOUT_PREFIX}project:"

/**
 * Stable DataStore preference key for a page's layout choice.
 * My issues, All projects, and each project id have their own key; epic tabs pass their project id
 * so they share their project's layout.
 */
fun layoutPrefKey(pageScope: String): String = when (pageScope) {
    MY_SCOPE -> MY_KEY
    ALL_SCOPE -> ALL_KEY
    else -> "$PROJECT_PREFIX$pageScope"
}

/** Decodes a persisted wire layout for [pageScope], enforcing no Board on My issues and defaulting to List. */
fun decodeLayoutForPage(raw: String?, pageScope: String): ProjectLayout {
    val parsed = ProjectLayout.entries.firstOrNull { it.wire == raw } ?: ProjectLayout.List
    return sanitizeLayoutForPage(parsed, pageScope)
}

/** Clamps a layout to what [pageScope] supports (My issues offers List and Daily, never Board). */
fun sanitizeLayoutForPage(layout: ProjectLayout, pageScope: String): ProjectLayout =
    if (pageScope == MY_SCOPE && layout == ProjectLayout.Board) ProjectLayout.List else layout

/**
 * Persists per-page layout choices (My issues, each project id, All projects) across app restarts
 * in DataStore Preferences.
 */
class LayoutStore(private val data: DataStore<Preferences>) {
    /** Reads every saved layout keyed by [layoutPrefKey]. */
    suspend fun loadAll(): Map<String, ProjectLayout> {
        val prefs = data.data.first()
        val out = LinkedHashMap<String, ProjectLayout>()
        for ((key, value) in prefs.asMap()) {
            val name = key.name
            if (!name.startsWith(LAYOUT_PREFIX)) continue
            val raw = value as? String ?: continue
            val scope = when {
                name == MY_KEY -> MY_SCOPE
                name == ALL_KEY -> ALL_SCOPE
                name.startsWith(PROJECT_PREFIX) -> name.removePrefix(PROJECT_PREFIX)
                else -> continue
            }
            out[name] = decodeLayoutForPage(raw, scope)
        }
        return out
    }

    suspend fun save(pageScope: String, layout: ProjectLayout) {
        val clean = sanitizeLayoutForPage(layout, pageScope)
        val prefKey = stringPreferencesKey(layoutPrefKey(pageScope))
        data.edit { it[prefKey] = clean.wire }
    }
}
