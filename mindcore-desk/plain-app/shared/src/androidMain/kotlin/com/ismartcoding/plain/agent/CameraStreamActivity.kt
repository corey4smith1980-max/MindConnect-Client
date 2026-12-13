package com.ismartcoding.plain.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import com.ismartcoding.plain.lib.logcat.LogCat

/**
 * MindCore-Desk 4.0.14: visible "your admin is opening the camera" screen.
 *
 * Android only lets an app use the camera from a foreground service that was started while the app was
 * visible. When the admin presses Start on the web app's Camera page, the phone shows this screen (with a
 * Stop button), starts the camera foreground service from here, then steps back after a moment. The camera
 * notification and Android's camera indicator stay on for as long as the camera is in use.
 */
class CameraStreamActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dismissPrompt(this)
        val sid = intent.getStringExtra(EXTRA_SESSION).orEmpty()
        val facing = intent.getStringExtra(EXTRA_FACING) ?: CameraStreamService.FACING_BACK
        val quality = intent.getIntExtra(EXTRA_QUALITY, 60)
        val fps = intent.getIntExtra(EXTRA_FPS, 8)
        if (sid.isBlank()) { finish(); return }

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setPadding(px(24), px(24), px(24), px(24))
        root.setBackgroundColor(0xCC000000.toInt())
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(px(20), px(20), px(20), px(16))
        card.background = GradientDrawable().apply { setColor(0xFF111633.toInt()); cornerRadius = px(18).toFloat() }
        val title = TextView(this)
        title.text = "MindCore-Desk remote camera"
        title.setTextColor(0xFFFFFFFF.toInt())
        title.textSize = 18f
        card.addView(title)
        val which = if (facing == CameraStreamService.FACING_FRONT) "front" else "back"
        val body = TextView(this)
        body.text = "Your admin is opening this phone's $which camera from the MindCore-Desk web app. " +
            "A notification stays on while the camera is in use. Tap Stop camera at any time."
        body.setTextColor(0xFFD1D5DB.toInt())
        body.textSize = 14f
        body.setPadding(0, px(8), 0, px(14))
        card.addView(body)
        val stop = Button(this)
        stop.text = "Stop camera"
        stop.isAllCaps = false
        stop.setTextColor(0xFFFFFFFF.toInt())
        stop.background = GradientDrawable().apply { setColor(0xFFB91C1C.toInt()); cornerRadius = px(22).toFloat() }
        stop.setOnClickListener {
            handler.removeCallbacksAndMessages(null)
            CameraStreamService.stopSession(sid)
            BetterDeskCdapAgent.notifyVideoEnded(sid, "The phone's user stopped the camera.")
            finish()
        }
        card.addView(stop)
        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        // Started from this visible screen, so Android allows the camera foreground service.
        if (!CameraStreamService.start(this, sid, facing, quality, fps)) {
            BetterDeskCdapAgent.notifyVideoEnded(sid, "Android did not allow the camera service to start.")
            finish()
            return
        }
        handler.postDelayed({
            if (!isFinishing) {
                if (!moveTaskToBack(true)) finish()
            }
        }, 2500L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_SESSION = "session_id"
        private const val EXTRA_FACING = "facing"
        private const val EXTRA_QUALITY = "quality"
        private const val EXTRA_FPS = "fps"
        private const val CHANNEL_ID = "mindcore_remote_camera_start"
        private const val NOTIFICATION_ID = 9923

        fun launch(context: Context, sessionId: String, facing: String, quality: Int, fps: Int) {
            val app = context.applicationContext
            val intent = Intent(app, CameraStreamActivity::class.java)
            intent.putExtra(EXTRA_SESSION, sessionId)
            intent.putExtra(EXTRA_FACING, facing)
            intent.putExtra(EXTRA_QUALITY, quality)
            intent.putExtra(EXTRA_FPS, fps)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { app.startActivity(intent) }.onFailure { err -> LogCat.w("CameraStreamActivity: launch failed: " + err.message) }
            postFullScreen(app, intent, facing)
        }

        fun dismissPrompt(context: Context) {
            runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        }

        private fun postFullScreen(app: Context, intent: Intent, facing: String) {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(CHANNEL_ID, "Remote camera requests", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "Tells you when the MindCore-Desk admin opens this phone's camera"
                ch.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(ch)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getActivity(app, 9924, intent, flags)
            val icon = app.resources.getIdentifier("notification", "drawable", app.packageName)
                .takeIf { it != 0 } ?: app.applicationInfo.icon
            val which = if (facing == CameraStreamService.FACING_FRONT) "front" else "back"
            val n = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(icon)
                .setContentTitle("Admin is opening your $which camera")
                .setContentText("Tap to see the MindCore-Desk remote camera screen.")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            runCatching { nm.notify(NOTIFICATION_ID, n) }
        }
    }
}
