package com.uesteibar.zirkular.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.RemoteViews
import com.uesteibar.zirkular.MainActivity
import com.uesteibar.zirkular.R
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.ui.components.projectIconOf
import com.uesteibar.zirkular.ui.daily.longDayLabel
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.issue.ISSUE_LINK_HOST
import com.uesteibar.zirkular.ui.shell.APP_LINK_SCHEME
import com.uesteibar.zirkular.ui.shell.ShellLink
import java.time.LocalDate
import java.time.ZonedDateTime

/** What the Today widget shows. */
sealed interface TodayWidgetScreen {
    data object SignedOut : TodayWidgetScreen

    /** Signed in, but this phone holds no copy of the workspace yet. */
    data object Loading : TodayWidgetScreen

    data class Ready(
        val now: ZonedDateTime,
        val content: TodayWidgetContent,
        val projects: Map<String, Project>,
    ) : TodayWidgetScreen
}

internal const val ACTION_CHECK = "com.uesteibar.zirkular.widget.action.CHECK"
internal const val ACTION_OPEN = "com.uesteibar.zirkular.widget.action.OPEN"
internal const val ACTION_REDRAW = "com.uesteibar.zirkular.widget.action.REDRAW"
internal const val EXTRA_ISSUE_KEY = "com.uesteibar.zirkular.widget.extra.ISSUE_KEY"

/** Rows, project heads, the Overdue head and the gap after the rows with a time. */
private const val ITEM_VIEW_TYPES = 4
private const val HEAD_ICON_DP = 13
/** The repeat mark on a recurring copy's row, the same size as a group head's project icon. */
private const val REPEAT_ICON_DP = 13
/** Only a due label that has passed is medium; a span is how a widget takes the weight off the others. */
private const val REGULAR_FAMILY = "sans-serif"

fun todayWidgetViews(context: Context, screen: TodayWidgetScreen): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_today)
    val today = (screen as? TodayWidgetScreen.Ready)?.now?.toLocalDate() ?: LocalDate.now()
    views.setTextViewText(R.id.widget_date, longDayLabel(today))
    val open = if (screen is TodayWidgetScreen.SignedOut) launchApp(context) else openLink(context, ShellLink.Daily.uri)
    views.setOnClickPendingIntent(R.id.widget_header, open)
    views.setOnClickPendingIntent(R.id.widget_body, open)
    if (screen is TodayWidgetScreen.SignedOut) {
        views.setViewVisibility(R.id.widget_new_issue, View.GONE)
    } else {
        views.setViewVisibility(R.id.widget_new_issue, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.widget_new_issue, openLink(context, ShellLink.NewIssueToday.uri))
    }
    when (screen) {
        TodayWidgetScreen.SignedOut -> showMessage(views, context.getString(R.string.widget_signed_out), withIcon = false)
        TodayWidgetScreen.Loading -> showMessage(views, context.getString(R.string.widget_syncing), withIcon = false)
        is TodayWidgetScreen.Ready ->
            if (screen.content.isEmpty) {
                showMessage(views, context.getString(R.string.widget_empty_title), withIcon = true)
            } else {
                showList(context, views, screen)
            }
    }
    return views
}

private fun showMessage(views: RemoteViews, title: String, withIcon: Boolean) {
    views.setViewVisibility(R.id.widget_list, View.GONE)
    views.setViewVisibility(R.id.widget_message, View.VISIBLE)
    views.setTextViewText(R.id.widget_message_title, title)
    val extras = if (withIcon) View.VISIBLE else View.GONE
    views.setViewVisibility(R.id.widget_message_icon, extras)
    views.setViewVisibility(R.id.widget_message_hint, extras)
}

private fun showList(context: Context, views: RemoteViews, screen: TodayWidgetScreen.Ready) {
    views.setViewVisibility(R.id.widget_list, View.VISIBLE)
    views.setViewVisibility(R.id.widget_message, View.GONE)
    views.setPendingIntentTemplate(R.id.widget_list, tapTemplate(context))
    val items = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(ITEM_VIEW_TYPES)
    val itemViews = screen.content.items.flatMap { item ->
        when (item) {
            is TodayWidgetItem.Header -> listOf(headerViews(context, item, screen.projects))
            is TodayWidgetItem.Row -> listOfNotNull(rowViews(context, item), if (item.gapAfter) gapViews(context) else null)
        }
    }
    itemViews.forEachIndexed { index, item -> items.addItem(index.toLong(), item) }
    views.setRemoteAdapter(R.id.widget_list, items.build())
}

private fun headerViews(context: Context, head: TodayWidgetItem.Header, projects: Map<String, Project>): RemoteViews {
    val layout = if (head.strong) R.layout.widget_item_overdue else R.layout.widget_item_group
    val views = RemoteViews(context.packageName, layout)
    views.setTextViewText(R.id.head_label, head.label)
    views.setTextViewText(R.id.head_count, head.count.toString())
    if (!head.strong) {
        val px = (HEAD_ICON_DP * context.resources.displayMetrics.density).toInt()
        views.setImageViewBitmap(R.id.head_icon, widgetIconBitmap(projectIconOf(projects[head.projectId]), px))
    }
    views.setOnClickFillInIntent(R.id.head, openFillIn(ShellLink.Daily.uri))
    return views
}

private fun gapViews(context: Context): RemoteViews =
    RemoteViews(context.packageName, R.layout.widget_item_gap)
        .apply { setOnClickFillInIntent(R.id.gap, openFillIn(ShellLink.Daily.uri)) }

private fun rowViews(context: Context, row: TodayWidgetItem.Row): RemoteViews {
    // The host reuses row views, so every row sets each property, checked or not.
    val views = RemoteViews(context.packageName, R.layout.widget_item_row)
    val key = row.issue.key
    val textColor = if (row.checked) R.color.widget_t4 else R.color.widget_t1
    views.setImageViewResource(R.id.row_check, if (row.checked) R.drawable.widget_check_done else R.drawable.widget_check_open)
    views.setContentDescription(R.id.row_check, context.getString(if (row.checked) R.string.widget_reopen else R.string.widget_mark_done))
    views.setTextViewText(R.id.row_title, if (row.checked) styled(row.issue.title, StrikethroughSpan()) else row.issue.title)
    views.setColorStateList(R.id.row_title, "setTextColor", textColor)
    views.setViewVisibility(R.id.row_repeat, if (row.recurring) View.VISIBLE else View.GONE)
    if (row.recurring) {
        val px = (REPEAT_ICON_DP * context.resources.displayMetrics.density).toInt()
        views.setImageViewBitmap(R.id.row_repeat, widgetIconBitmap(ZkIcons.Repeat, px))
    }
    val due = row.due
    views.setViewVisibility(R.id.row_due, if (due == null) View.GONE else View.VISIBLE)
    if (due != null) {
        val strong = due.late && !row.checked
        val dueColor = if (row.checked) R.color.widget_t4 else if (due.late) R.color.widget_t1 else R.color.widget_t3
        views.setTextViewText(R.id.row_due, if (strong) due.label else styled(due.label, TypefaceSpan(REGULAR_FAMILY)))
        views.setColorStateList(R.id.row_due, "setTextColor", dueColor)
    }
    val checkTap = when (row.check) {
        CheckAction.Toggle -> Intent(ACTION_CHECK).putExtra(EXTRA_ISSUE_KEY, key)
        CheckAction.OpenIssue -> openFillIn(issueUri(key))
    }
    views.setOnClickFillInIntent(R.id.row_check, checkTap)
    views.setOnClickFillInIntent(R.id.row, openFillIn(ShellLink.Daily.uri))
    return views
}

private fun styled(text: String, span: Any): SpannableString =
    SpannableString(text).apply { setSpan(span, 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

private fun issueUri(key: String): Uri =
    Uri.Builder().scheme(APP_LINK_SCHEME).authority(ISSUE_LINK_HOST).appendPath(key).build()

/** Every tap inside the list comes to the widget's receiver, which marks Done or opens the app. */
private fun tapTemplate(context: Context): PendingIntent = PendingIntent.getBroadcast(
    context,
    0,
    Intent(context, TodayWidgetProvider::class.java),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
)

private fun openFillIn(uri: Uri): Intent = Intent(ACTION_OPEN).setData(uri)

private fun openLink(context: Context, uri: Uri): PendingIntent =
    PendingIntent.getActivity(context, 0, appLinkIntent(context, uri), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

private fun launchApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context,
    0,
    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** The app on a `zirkular://` link, as a tap that leaves the home screen. */
internal fun appLinkIntent(context: Context, uri: Uri): Intent =
    Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
