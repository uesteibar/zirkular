package com.uesteibar.zirkular.push

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.uesteibar.zirkular.MainActivity
import com.uesteibar.zirkular.R

/**
 * The phone's notifications for pushes: one per issue, tagged with its workspace and key, all under one summary.
 * A tap opens the issue or its request, in its workspace, through the app's own `zirkular://` links.
 */
class PushNotifier(private val context: Context) : PushNotifications {
    private val manager = NotificationManagerCompat.from(context)

    fun createChannels() {
        PushChannel.entries.forEach { channel ->
            manager.createNotificationChannel(
                NotificationChannel(
                    channel.id,
                    channel.label,
                    if (channel.urgent) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun show(spec: NotificationSpec) {
        createChannels()
        val reminder = spec.channel == PushChannel.Due
        // A reminder has a clock where the face goes. A picture that cannot be drawn costs the picture, never the notification.
        val picture = runCatching { if (reminder) clockBitmap() else spec.author?.let { avatarBitmap(context, it) } }.getOrNull()
        val notification = NotificationCompat.Builder(context, spec.channel.id)
            .setSmallIcon(R.drawable.ic_stat_zirkular)
            .setLargeIcon(picture)
            .setContentTitle(spec.title)
            .setContentText(spec.text)
            .setSubText(spec.workspace)
            .setStyle(NotificationCompat.BigTextStyle().bigText(spec.text))
            .setContentIntent(open(spec))
            .setAutoCancel(true)
            .setOnlyAlertOnce(spec.onlyAlertOnce)
            .setSilent(spec.silent)
            .setGroup(GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setCategory(if (reminder) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_MESSAGE)
            .build()
        // Post the summary first when it is the first, so the system groups the child under it from the start.
        val up = (issuesUp() + spec.tag).distinct()
        postSummary(up.size, spec.channel)
        manager.notify(spec.tag, spec.id, notification)
    }

    @SuppressLint("MissingPermission")
    override fun clear(tag: String) {
        manager.cancel(tag, NotificationRules.idFor(tag))
        val left = NotificationRules.remainingAfterClear(issuesUp(), tag)
        if (NotificationRules.summaryNeeded(left)) postSummary(left, PushChannel.Mentions) else manager.cancel(NotificationRules.SUMMARY_ID)
    }

    /** Every notification this app has up, whatever its state: used when the person signs out. */
    fun clearAll() = manager.cancelAll()

    @SuppressLint("MissingPermission")
    private fun postSummary(issues: Int, channel: PushChannel) {
        if (!NotificationRules.summaryNeeded(issues)) return
        val summary = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_stat_zirkular)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(NotificationRules.summaryText(issues))
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(NotificationRules.SUMMARY_ID, summary)
    }

    /** The tags of the issues that have a notification up now: the summary has none. */
    private fun issuesUp(): List<String> =
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .activeNotifications.mapNotNull { it.tag }

    private fun open(spec: NotificationSpec): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(spec.link), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, spec.id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val GROUP = "zirkular.issues"
    }
}
