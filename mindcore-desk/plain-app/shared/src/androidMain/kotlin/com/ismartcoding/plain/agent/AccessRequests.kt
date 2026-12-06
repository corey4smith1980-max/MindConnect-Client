package com.ismartcoding.plain.agent

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ismartcoding.plain.lib.logcat.LogCat
import com.ismartcoding.plain.services.PlainAccessibilityService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * MindCore-Desk feature-access requests.
 *
 * The admin console can (1) read which features this phone has allowed and (2) ask the phone's user to allow one
 * that is still missing. A request never grants anything by itself: it opens the visible MindCore-Desk chat screen
 * (plus a notification) where the user taps Allow, which shows Android's own system prompt, or Not now.
 * Automatic reminders are limited to once a day (see ControlHubPermissionGate); operator requests are on demand.
 */
object AccessRequests {
    private const val TAG = "AccessRequests"
    const val ACTIVITY_CLASS = "com.ismartcoding.plain.permissions.ControlHubPermissionActivity"
    const val EXTRA_PERMISSION = "mc_access_permission"
    const val EXTRA_REQUESTED_BY = "mc_access_requested_by"
    private const val CHANNEL_ID = "mindcore_access_requests"
    private const val NOTIFICATION_ID = 9921

    data class Feature(val key: String, val label: String, val reason: String, val runtime: List<String>)

    val FEATURES: List<Feature> = buildList {
        add(Feature("sms", "SMS (read & send)", "Lets the admin web app read and send text messages.", listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)))
        add(Feature("phone", "Phone calls", "Lets the admin web app place calls you can see on this phone.", listOf(Manifest.permission.CALL_PHONE)))
        add(Feature("call_log", "Call log", "Shows recent calls in the admin web app.", listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)))
        add(Feature("contacts", "Contacts", "Shows and edits contacts from the admin web app.", listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)))
        add(Feature("phone_state", "Phone state", "Reports SIM and network status.", listOf(Manifest.permission.READ_PHONE_STATE)))
        add(Feature("camera", "Camera", "Used when the admin starts a camera feature.", listOf(Manifest.permission.CAMERA)))
        add(Feature("microphone", "Microphone", "Used for audio features you start from the admin web app.", listOf(Manifest.permission.RECORD_AUDIO)))
        add(Feature("location", "Location", "Reports this phone's location.", listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)))
        if (Build.VERSION.SDK_INT >= 29) add(Feature("background_location", "Location all the time", "Keeps location available while the app is in the background.", listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)))
        if (Build.VERSION.SDK_INT >= 33) add(Feature("notifications", "Notifications", "Lets MindCore-Desk show its status and requests.", listOf(Manifest.permission.POST_NOTIFICATIONS)))
        if (Build.VERSION.SDK_INT >= 33) {
            add(Feature("media", "Photos, videos & audio", "Lets the admin web app browse media.", listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)))
        } else {
            add(Feature("storage", "Storage", "Lets the admin web app browse files and media.", listOf(Manifest.permission.READ_EXTERNAL_STORAGE)))
        }
        if (Build.VERSION.SDK_INT >= 31) add(Feature("bluetooth", "Nearby devices", "Reports Bluetooth status.", listOf(Manifest.permission.BLUETOOTH_CONNECT)))
        add(Feature("all_files", "All files access", "Lets the admin web app browse and transfer files.", emptyList()))
        add(Feature("battery", "Battery exemption", "Stops Android from killing the agent in the background.", emptyList()))
        add(Feature("overlay", "Display over other apps", "Lets MindCore-Desk show requests while another app is open.", emptyList()))
        add(Feature("notification_listener", "Notification access", "Shows this phone's notifications in the admin web app.", emptyList()))
        add(Feature("accessibility", "Accessibility (remote control)", "Lets the admin tap, swipe and type during a screen share you can see.", emptyList()))
        add(Feature("screen_capture", "Screen capture (screen share)", "Lets the admin see this screen during a session. Android shows its own prompt and a cast icon.", emptyList()))
    }

    fun feature(key: String): Feature? = FEATURES.firstOrNull { it.key == key }

    private fun has(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun isGranted(ctx: Context, key: String): Boolean {
        val f = feature(key) ?: return true
        if (f.runtime.isNotEmpty()) return f.runtime.all { has(ctx, it) }
        return when (key) {
            "all_files" -> Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
            "battery" -> (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
            "overlay" -> Settings.canDrawOverlays(ctx)
            "notification_listener" -> (Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: "")
                .split(":").any { it.contains(ctx.packageName) }
            "accessibility" -> runCatching { PlainAccessibilityService.isEnabled(ctx) }.getOrDefault(false)
            "screen_capture" -> BetterDeskCdapAgent.hasScreenCapture()
            else -> true
        }
    }

    fun missing(ctx: Context): List<Feature> = FEATURES.filterNot { isGranted(ctx, it.key) }

    /** Status for the admin console: answers a console request, never pushed by the phone. */
    fun status(ctx: Context): JsonObject = buildJsonObject {
        put("permissions", buildJsonArray {
            FEATURES.forEach { f ->
                add(buildJsonObject {
                    put("key", f.key)
                    put("label", f.label)
                    put("granted", isGranted(ctx, f.key))
                })
            }
        })
        put("sdk", Build.VERSION.SDK_INT)
    }

    /** Shows the operator's request to the phone user. Returns a result object for the console. */
    fun request(ctx: Context, key: String, by: String): JsonObject {
        val f = feature(key) ?: return buildJsonObject { put("requested", key); put("prompted", false); put("error", "unknown_or_not_applicable") }
        if (isGranted(ctx, key)) return buildJsonObject { put("requested", key); put("prompted", false); put("already_granted", true) }
        val app = ctx.applicationContext
        val intent = Intent().apply {
            component = ComponentName(app.packageName, ACTIVITY_CLASS)
            putExtra(EXTRA_PERMISSION, key)
            putExtra(EXTRA_REQUESTED_BY, by.take(64))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val started = runCatching { app.startActivity(intent) }.isSuccess
        postNotice(app, intent, f)
        LogCat.d("$TAG: operator request for ${f.key} shown (activity=$started)")
        return buildJsonObject { put("requested", key); put("prompted", true); put("label", f.label) }
    }

    private fun postNotice(app: Context, intent: Intent, f: Feature) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Access requests", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Feature-access requests from your MindCore-Desk admin console"
                },
            )
        }
        val pi = PendingIntent.getActivity(app, 9922, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val icon = app.resources.getIdentifier("notification", "drawable", app.packageName).takeIf { it != 0 } ?: app.applicationInfo.icon
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("MindCore-Desk access request")
            .setContentText("Your admin console asks to allow: ${f.label}. Tap to review.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    fun dismissNotification(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }
}
