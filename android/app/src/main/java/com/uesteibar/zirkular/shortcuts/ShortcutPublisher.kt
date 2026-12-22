package com.uesteibar.zirkular.shortcuts

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.util.Log
import androidx.core.net.toUri
import com.uesteibar.zirkular.MainActivity
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val TAG = "ZkShortcuts"

/** Keeps the app icon's long-press list in step with the member's workspaces and the open one. */
class ShortcutPublisher(private val context: Context) {
    private val manager = context.getSystemService(ShortcutManager::class.java)

    suspend fun follow(sessions: Flow<StoredSession?>) {
        sessions.map(::appShortcuts).distinctUntilChanged().collect(::publish)
    }

    /** The system refuses a list while it thinks the app sends too many; the next change sends all of it again. */
    private fun publish(shortcuts: List<AppShortcut>) {
        val rows = shortcuts.mapIndexed { rank, shortcut -> info(shortcut, rank) }
        runCatching { manager.dynamicShortcuts = rows }.onFailure { Log.w(TAG, "shortcuts not set", it) }
    }

    private fun info(shortcut: AppShortcut, rank: Int): ShortcutInfo =
        ShortcutInfo.Builder(context, shortcut.id)
            .setShortLabel(shortcut.label)
            .setIcon(shortcut.icon.draw(context))
            .setRank(rank)
            .setIntent(Intent(Intent.ACTION_VIEW, shortcut.link.text.toUri(), context, MainActivity::class.java))
            .build()
}
