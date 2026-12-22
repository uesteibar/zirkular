package com.uesteibar.zirkular.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import com.uesteibar.zirkular.ZirkularApp
import kotlinx.coroutines.launch

/**
 * The Today widget's receiver: the system's updates (every 30 minutes), the redraws when a due time passes, at
 * midnight and when the phone's clock or time zone changes, and taps inside the list. A tap on a check marks Done here,
 * without opening the app; any other tap opens it.
 */
class TodayWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        refreshTodayWidget(context).invokeOnCompletion { pending.finish() }
    }

    override fun onDisabled(context: Context) {
        widgets(context).cancelClockRedraw()
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_CHECK -> {
                val key = intent.getStringExtra(EXTRA_ISSUE_KEY) ?: return
                val app = context.applicationContext as ZirkularApp
                val pending = goAsync()
                app.scope.launch {
                    try {
                        app.todayWidgets.onCheckTapped(key)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_OPEN -> intent.data?.let { context.startActivity(appLinkIntent(context, it)) }
            ACTION_REDRAW, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> widgets(context).redraw()
            else -> super.onReceive(context, intent)
        }
    }

    private fun widgets(context: Context) = (context.applicationContext as ZirkularApp).todayWidgets
}
