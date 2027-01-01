package org.foggyden.pluralware.mobile.following

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.foggyden.pluralware.mobile.MainActivity
import org.foggyden.pluralware.mobile.R
import org.foggyden.pluralware.shared.notify.SwitchPayload

/**
 * Posts a followed system's switch. One notification per system, replaced on
 * each switch (tagged by the follow's instance), so a backlog delivered after
 * being offline collapses to the current state (docs/notifications-design.md §4.2).
 */
object FollowNotifications {
    private const val CHANNEL_ID = "friends_fronters"
    private const val ID = 1
    // Beside a switch's, not in its place.
    private const val TEST_ID = 2

    fun show(context: Context, instance: String, payload: SwitchPayload) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(payload.system)
            .setContentText(payload.text)
            .setContentIntent(openFollowed(context, instance))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .apply { payload.switchedAtInstant?.let { setWhen(it.toEpochMilli()).setShowWhen(true) } }
            .build()
        try {
            manager.notify(instance, if (payload.test) TEST_ID else ID, notification)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the post; nothing to do.
        }
    }

    /** The follow code for [system] changed; until they get the new one, nothing arrives. */
    fun showCodeChanged(context: Context, instance: String, system: String) = showTrouble(
        context, instance, "Send $system your new follow code",
        "Your push service changed your address. Until they have the new code, their switches won't reach you.",
    )

    /** The push service dropped the follow of [system]; nothing arrives until it's followed again. */
    fun showStopped(context: Context, instance: String, system: String) = showTrouble(
        context, instance, "You've stopped hearing from $system",
        "Your push app dropped them, so their switches don't reach you. Open PluralWare to follow them again.",
    )

    private fun showTrouble(context: Context, instance: String, title: String, text: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle())
            .setContentIntent(openFollowed(context, instance))
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(instance, ID, notification)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the post; the app still shows it.
        }
    }

    /** False if a followed system's notifications wouldn't show: turned off for the app, or just these. */
    fun areOn(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        val channel = manager.getNotificationChannelCompat(CHANNEL_ID)
        return manager.areNotificationsEnabled() && channel?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    fun cancel(context: Context, instance: String) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(instance, ID)
        manager.cancel(instance, TEST_ID)
    }

    // A request code per system: intents that differ only in extras would share one PendingIntent.
    private fun openFollowed(context: Context, instance: String): PendingIntent = PendingIntent.getActivity(
        context,
        instance.hashCode(),
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SCREEN, MainActivity.SCREEN_FOLLOWED)
            .putExtra(MainActivity.EXTRA_INSTANCE, instance)
            // SINGLE_TOP: an app already open goes there, rather than starting over and losing what was being typed.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Friends' fronters",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = "Switches from systems you follow." }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
