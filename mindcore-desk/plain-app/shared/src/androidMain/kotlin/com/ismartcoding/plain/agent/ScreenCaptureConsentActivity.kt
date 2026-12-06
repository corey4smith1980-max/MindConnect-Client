package com.ismartcoding.plain.agent

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat

/**
 * Visible MediaProjection consent prompt launched when a CDAP desktop session
 * starts and no screen-capture grant is attached yet. Also posts a full-screen
 * notification so the prompt can appear when the app is in the background
 * (Android 10+ background activity limits).
 */
class ScreenCaptureConsentActivity : ComponentActivity() {

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val ok = result.resultCode == Activity.RESULT_OK && result.data != null
        if (ok) {
            BetterDeskAgentService.grantScreenCapture(this, result.resultCode, result.data!!)
        }
        dismissPrompt(this)
        BetterDeskCdapAgent.onScreenCaptureConsentResult(ok)
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        overridePendingTransition(0, 0)
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            BetterDeskCdapAgent.onScreenCaptureConsentResult(false)
            finish()
            return
        }
        runCatching { projectionLauncher.launch(mpm.createScreenCaptureIntent()) }
            .onFailure {
                BetterDeskCdapAgent.onScreenCaptureConsentResult(false)
                finish()
            }
    }

    companion object {
        private const val CHANNEL_ID = "mindcore_screen_capture"
        private const val NOTIFICATION_ID = 9913

        fun prompt(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            runCatching { app.startActivity(intent) }
            postFullScreenNotification(app, intent)
        }

        fun dismissPrompt(context: Context) {
            runCatching {
                context.applicationContext.getSystemService(NotificationManager::class.java)
                    ?.cancel(NOTIFICATION_ID)
            }
        }

        private fun postFullScreenNotification(app: Context, intent: Intent) {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Screen capture",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Asks you to allow screen capture for a MindCore-Desk remote session"
                        setBypassDnd(true)
                        lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    },
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val content = PendingIntent.getActivity(app, 9911, intent, flags)
            val fullScreen = PendingIntent.getActivity(app, 9912, intent, flags)
            val icon = app.resources.getIdentifier("notification", "drawable", app.packageName)
                .takeIf { it != 0 }
                ?: app.applicationInfo.icon
            val notification = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(icon)
                .setContentTitle("MindCore-Desk remote session")
                .setContentText("Tap Allow so this device can share its screen.")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setFullScreenIntent(fullScreen, true)
                .setContentIntent(content)
                .setAutoCancel(true)
                .setOngoing(true)
                .build()
            runCatching { nm.notify(NOTIFICATION_ID, notification) }
        }
    }
}
