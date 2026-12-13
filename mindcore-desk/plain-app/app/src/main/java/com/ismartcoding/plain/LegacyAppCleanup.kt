package com.ismartcoding.plain

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat

/**
 * 4.0.13 renamed the app package to network.mindcore.desk. Android treats that as a different app, so the old
 * MindCore-Desk (com.ismartcoding.plain.debug, 4.0.12 and older) stays installed and keeps running its own agent.
 * This shows one notification with "Uninstall old app", which opens Android's own uninstall confirmation.
 */
object LegacyAppCleanup {
    private val LEGACY = listOf("com.ismartcoding.plain.debug", "com.ismartcoding.plain")
    private const val CHANNEL_ID = "mindcore_legacy_app"
    private const val NOTIFICATION_ID = 9931

    fun legacyInstalled(ctx: Context): String? = LEGACY.firstOrNull { pkg ->
        pkg != ctx.packageName && runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }
            .getOrElse { it !is PackageManager.NameNotFoundException && false }
    }

    fun check(ctx: Context) {
        val app = ctx.applicationContext
        val pkg = legacyInstalled(app)
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (pkg == null) {
            runCatching { nm.cancel(NOTIFICATION_ID) }
            return
        }
        runCatching {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Old app version", NotificationManager.IMPORTANCE_HIGH))
            }
            val delete = Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(app, 9932, delete, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val icon = app.resources.getIdentifier("notification", "drawable", app.packageName).takeIf { it != 0 } ?: app.applicationInfo.icon
            val n = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(icon)
                .setContentTitle("Remove the old MindCore-Desk app")
                .setStyle(NotificationCompat.BigTextStyle().bigText("MindCore-Desk 4.0.13 is installed as a new app. Uninstall the old version so only one agent runs on this phone."))
                .setContentText("Tap to uninstall the old version.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi)
                .addAction(0, "Uninstall old app", pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, n)
        }
    }
}
