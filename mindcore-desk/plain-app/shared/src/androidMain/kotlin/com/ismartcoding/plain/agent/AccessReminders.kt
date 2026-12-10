package com.ismartcoding.plain.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * MindCore-Desk 6-hour access re-requests.
 *
 * If any setup access (runtime permissions, all-files, battery exemption, overlay, notification
 * access, accessibility) is still denied or was cancelled, a WorkManager job posts a normal
 * notification every 6 hours. The next time the app is open (or the notification is tapped)
 * the standard Android permission dialogs / Settings pages are shown again, one by one.
 * The phone's user always makes the choice; nothing is granted or clicked automatically.
 * Screen capture is never part of this — it is only asked when an admin starts a screen share.
 */
object AccessReminders {
    const val INTERVAL_MS = 6 * 60 * 60 * 1000L
    const val WORK_NAME = "mindcore-access-rerequest"
    private const val PREFS = "control_hub_permissions"
    private const val K_LAST_ASK = "access_last_in_app_ask_ms"
    private const val K_LAST_NOTICE = "access_last_notice_ms"
    private const val K_PENDING = "access_review_pending"
    private const val CHANNEL_ID = "mindcore_access_reminders"
    private const val NOTIFICATION_ID = 9931

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun missing(ctx: Context): List<AccessRequests.Feature> = AccessRequests.setupMissing(ctx)

    /** In-app check: true when something is missing and 6 h passed since the last in-app ask, or a reminder is pending. */
    fun isDue(ctx: Context): Boolean {
        if (missing(ctx).isEmpty()) return false
        val p = prefs(ctx)
        if (p.getBoolean(K_PENDING, false)) return true
        return System.currentTimeMillis() - p.getLong(K_LAST_ASK, 0L) >= INTERVAL_MS
    }

    fun markAsked(ctx: Context) {
        prefs(ctx).edit().putLong(K_LAST_ASK, System.currentTimeMillis()).putBoolean(K_PENDING, false).apply()
        dismiss(ctx)
    }

    /** Called by the periodic worker (about every 6 h). */
    fun onPeriodicCheck(ctx: Context) {
        val app = ctx.applicationContext
        val list = missing(app)
        if (list.isEmpty()) {
            prefs(app).edit().putBoolean(K_PENDING, false).apply()
            dismiss(app)
            return
        }
        val p = prefs(app)
        val now = System.currentTimeMillis()
        // WorkManager may run a little early; allow 30 min of slack.
        if (now - p.getLong(K_LAST_NOTICE, 0L) < INTERVAL_MS - 30 * 60 * 1000L) return
        p.edit().putLong(K_LAST_NOTICE, now).putBoolean(K_PENDING, true).apply()
        postNotice(app, list)
    }

    private fun postNotice(app: Context, list: List<AccessRequests.Feature>) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Access reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Reminds you every 6 hours about MindCore-Desk access that is still not allowed"
                },
            )
        }
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } ?: return
        val pi = PendingIntent.getActivity(app, 9932, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val names = list.joinToString(", ") { it.label }
        val icon = app.resources.getIdentifier("notification", "drawable", app.packageName).takeIf { it != 0 } ?: app.applicationInfo.icon
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("MindCore-Desk needs access")
            .setContentText("Still not allowed: $names")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Still not allowed: $names.\nTap to review. Android will ask you again and you choose Allow or Don't allow."))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    fun dismiss(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }
}
