package com.ismartcoding.plain.agent

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ismartcoding.plain.Prefs
import com.ismartcoding.plain.features.web.AccessFeature
import com.ismartcoding.plain.lib.logcat.LogCat
import com.ismartcoding.plain.models.WebAccessRequest
import com.ismartcoding.plain.platform.permissions.isGranted as plainSystemGranted
import com.ismartcoding.plain.ui.app.MainViewModel
import com.ismartcoding.plain.ui.web.managedFileAccessFeatures
import com.ismartcoding.plain.services.PlainAccessibilityService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * MindCore-Desk feature-access requests.
 *
 * Operator pushes never require opening the full app first: they surface as (1) a system overlay
 * when Display over other apps is allowed, and/or (2) an actionable heads-up notification with
 * Allow / Not now. The branded chat screen remains available via "Open chat".
 * Screen capture is never prompted at install — only when an active remote screen session starts.
 */
object AccessRequests {
    private const val TAG = "AccessRequests"
    const val ACTIVITY_CLASS = "com.ismartcoding.plain.permissions.ControlHubPermissionActivity"
    const val PROMPT_ACTIVITY_CLASS = "com.ismartcoding.plain.agent.AccessPromptActivity"
    const val RECEIVER_CLASS = "com.ismartcoding.plain.agent.AccessRequestReceiver"
    const val EXTRA_PERMISSION = "mc_access_permission"
    const val EXTRA_REQUESTED_BY = "mc_access_requested_by"
    const val EXTRA_ACTION = "mc_access_action"
    const val ACTION_ALLOW = "allow"
    const val ACTION_DECLINE = "decline"
    const val ACTION_CHAT = "chat"
    private const val CHANNEL_ID = "mindcore_access_requests"
    private const val NOTIFICATION_ID = 9921
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var overlayView: View? = null
    @Volatile private var overlayKey: String? = null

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
        // 4.0.14: "Install unknown apps" for installs sent from the web app's Apps page (Android still confirms each install).
        add(Feature("install_apps", "Install apps", "Lets the admin send app installs from the web app. Android still asks you to confirm each one.", emptyList()))
        add(Feature("overlay", "Display over other apps", "Lets MindCore-Desk show access requests over whatever is on screen.", emptyList()))
        add(Feature("notification_listener", "Notification access", "Shows this phone's notifications in the admin web app.", emptyList()))
        add(Feature("accessibility", "Accessibility (remote control)", "Lets the admin tap, swipe and type during a screen share you can see.", emptyList()))
        add(Feature("screen_capture", "Screen capture (screen share)", "Lets the admin see this screen during a session. Android shows its own prompt and a cast icon.", emptyList()))
    }

    /** Setup / reminder queue — never includes screen_capture (that is asked only for an active session). */
    // 4.0.14: install_apps is asked only when an install is sent (not in the start-up / reminder queue).
    fun setupMissing(ctx: Context): List<Feature> = missing(ctx).filter { it.key != "screen_capture" && it.key != "install_apps" }

    fun feature(key: String): Feature? = FEATURES.firstOrNull { it.key == key }

    private fun has(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    /**
     * 4.0.13: panel keys that are web-app features. These must be granted through the SAME path as the web app's
     * per-feature "Request access" button (SystemAppHost "systemRequestAccess" -> WebAccessRequestDialog ->
     * "Grant access" -> requestSystemAccess() + Prefs.setApiAccess()). Before 4.0.13 the automated/bulk requests
     * only asked Android for the OS permission and never switched on the web feature (Prefs.apiAccessFeatures),
     * so the web app kept answering NO_PERMISSION even after the user tapped Allow.
     */
    fun plainFeatures(key: String): Set<AccessFeature>? = when (key) {
        "sms" -> setOf(AccessFeature.SMS)
        "call_log" -> setOf(AccessFeature.CALLS)
        "phone" -> setOf(AccessFeature.CALL_PHONE)
        "contacts" -> setOf(AccessFeature.CONTACTS)
        "phone_state" -> setOf(AccessFeature.PHONE_NUMBER)
        "media", "storage", "all_files" -> managedFileAccessFeatures
        "notification_listener" -> setOf(AccessFeature.NOTIFICATIONS)
        else -> null
    }

    /** Panel key for a web-app AccessFeature name (the manual request's payload), e.g. "FILES" -> "all_files". */
    fun keyForFeature(name: String): String? {
        val f = runCatching { AccessFeature.valueOf(name.trim().uppercase()) }.getOrNull() ?: return null
        return FEATURES.map { it.key }.firstOrNull { plainFeatures(it)?.contains(f) == true }
    }

    private fun plainGranted(features: Set<AccessFeature>): Boolean =
        features.all { it.plainSystemGranted() } && Prefs.apiAccessFeatures.value.containsAll(features)

    /**
     * Opens the web app's own access dialog ("Allow remote access to Files on this device?" -> Grant access).
     * Identical to SystemAppHost "systemRequestAccess"; the user still taps Grant on the phone.
     */
    fun requestViaWebAccessDialog(ctx: Context, features: Set<AccessFeature>) {
        val app = ctx.applicationContext
        val feature = if (AccessFeature.FILES in features) AccessFeature.FILES else features.first()
        mainHandler.post {
            MainViewModel.pendingWebAccessRequest.value = WebAccessRequest(feature)
            runCatching {
                val main = Intent(app, Class.forName("com.ismartcoding.plain.MainActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                app.startActivity(main)
            }.onFailure { LogCat.w("$TAG: could not open app for access dialog: ${it.message}") }
        }
    }

    fun isGranted(ctx: Context, key: String): Boolean {
        val f = feature(key) ?: return true
        plainFeatures(key)?.let { return plainGranted(it) }
        if (f.runtime.isNotEmpty()) return f.runtime.all { has(ctx, it) }
        return when (key) {
            "all_files" -> Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
            "battery" -> (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
            "overlay" -> Settings.canDrawOverlays(ctx)
            "install_apps" -> runCatching { ctx.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
            "notification_listener" -> (Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: "")
                .split(":").any { it.contains(ctx.packageName) }
            "accessibility" -> runCatching { PlainAccessibilityService.isEnabled(ctx) }.getOrDefault(false)
            "screen_capture" -> BetterDeskCdapAgent.hasScreenCapture()
            else -> true
        }
    }

    fun missing(ctx: Context): List<Feature> = FEATURES.filterNot { isGranted(ctx, it.key) }

    fun status(ctx: Context): JsonObject = buildJsonObject {
        put("permissions", buildJsonArray {
            FEATURES.forEach { f ->
                add(buildJsonObject {
                    put("key", f.key)
                    put("label", f.label)
                    put("granted", isGranted(ctx, f.key))
                    plainFeatures(f.key)?.let { fs ->
                        put("web_features", buildJsonArray { fs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.name)) } })
                        put("web_enabled", Prefs.apiAccessFeatures.value.containsAll(fs))
                    }
                })
            }
        })
        put("sdk", Build.VERSION.SDK_INT)
        put("overlay_ready", Settings.canDrawOverlays(ctx))
    }

    /**
     * Shows the operator's request without requiring the user to open the app.
     * Prefer system overlay + actionable heads-up; chat screen is optional.
     */
    fun request(ctx: Context, key: String, by: String): JsonObject {
        val f = feature(key) ?: return buildJsonObject { put("requested", key); put("prompted", false); put("error", "unknown_or_not_applicable") }
        if (isGranted(ctx, key)) return buildJsonObject { put("requested", key); put("prompted", false); put("already_granted", true) }
        val app = ctx.applicationContext
        val who = by.take(64).ifBlank { "admin" }

        // Screen capture for an active remote session uses the dedicated consent flow (full-screen intent).
        if (key == "screen_capture") {
            ScreenCaptureConsentActivity.prompt(app)
            postNotice(app, f, who, includeOverlay = false)
            return buildJsonObject { put("requested", key); put("prompted", true); put("label", f.label); put("via", "screen_consent") }
        }

        postNotice(app, f, who, includeOverlay = true)
        val overlayShown = if (Settings.canDrawOverlays(app)) {
            mainHandler.post { showOverlay(app, f, who) }
            true
        } else {
            // Without overlay permission, still surface a compact prompt activity (not the full chat).
            startPrompt(app, f.key, who, "card")
            false
        }
        LogCat.d("$TAG: operator request for ${f.key} (overlay=$overlayShown)")
        return buildJsonObject {
            put("requested", key)
            put("prompted", true)
            put("label", f.label)
            put("overlay", overlayShown)
            put("heads_up", true)
        }
    }

    fun startPrompt(app: Context, key: String, by: String, action: String) {
        val intent = Intent().apply {
            component = ComponentName(app.packageName, PROMPT_ACTIVITY_CLASS)
            putExtra(EXTRA_PERMISSION, key)
            putExtra(EXTRA_REQUESTED_BY, by)
            putExtra(EXTRA_ACTION, action)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { app.startActivity(intent) }
    }

    fun openChat(app: Context, key: String, by: String) {
        val intent = Intent().apply {
            component = ComponentName(app.packageName, ACTIVITY_CLASS)
            putExtra(EXTRA_PERMISSION, key)
            putExtra(EXTRA_REQUESTED_BY, by)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { app.startActivity(intent) }
        dismissOverlay(app)
        dismissNotification(app)
    }

    fun decline(app: Context, key: String) {
        LogCat.d("$TAG: declined $key")
        dismissOverlay(app)
        dismissNotification(app)
    }

    private fun postNotice(app: Context, f: Feature, by: String, includeOverlay: Boolean) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Access requests", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Feature-access requests from your MindCore-Desk admin console"
                    setBypassDnd(true)
                    enableVibration(true)
                },
            )
        }
        // 4.0.13: Allow / Open chat open an activity directly. A broadcast receiver that then starts an activity
        // (notification trampoline) is blocked on Android 12+, so tapping Allow used to do nothing.
        val allowPi = activityAction(app, 9922, PROMPT_ACTIVITY_CLASS, f.key, by, ACTION_ALLOW)
        val declinePi = pendingAction(app, 9923, f.key, by, ACTION_DECLINE)
        val chatPi = activityAction(app, 9924, ACTIVITY_CLASS, f.key, by, ACTION_CHAT)
        val icon = app.resources.getIdentifier("notification", "drawable", app.packageName).takeIf { it != 0 } ?: app.applicationInfo.icon
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("MindCore-Desk access request")
            .setContentText("$by asks to allow: ${f.label}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$by asks to allow: ${f.label}.\n${f.reason}"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(allowPi)
            .addAction(0, "Allow", allowPi)
            .addAction(0, "Not now", declinePi)
            .addAction(0, "Open chat", chatPi)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
        if (includeOverlay) { /* overlay handled by caller */ }
    }

    private fun activityAction(app: Context, req: Int, cls: String, key: String, by: String, action: String): PendingIntent {
        val i = Intent().apply {
            component = ComponentName(app.packageName, cls)
            putExtra(EXTRA_PERMISSION, key)
            putExtra(EXTRA_REQUESTED_BY, by)
            putExtra(EXTRA_ACTION, action)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(app, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun pendingAction(app: Context, req: Int, key: String, by: String, action: String): PendingIntent {
        val i = Intent().apply {
            component = ComponentName(app.packageName, RECEIVER_CLASS)
            putExtra(EXTRA_PERMISSION, key)
            putExtra(EXTRA_REQUESTED_BY, by)
            putExtra(EXTRA_ACTION, action)
        }
        return PendingIntent.getBroadcast(app, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showOverlay(app: Context, f: Feature, by: String) {
        dismissOverlay(app)
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = app.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(0xF00F1430.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF2A2F5A.toInt())
            }
            elevation = dp(12).toFloat()
        }
        card.addView(TextView(app).apply {
            text = "MindCore-Desk"
            setTextColor(0xFF00C2FF.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(app).apply {
            text = "$by asks to allow"
            setTextColor(0xFF9CA3AF.toInt())
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(TextView(app).apply {
            text = f.label
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(6))
        })
        card.addView(TextView(app).apply {
            text = f.reason
            setTextColor(0xFFD1D5DB.toInt())
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        })
        val row = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL }
        fun actionBtn(label: String, primary: Boolean, onClick: () -> Unit): Button {
            return Button(app).apply {
                text = label
                isAllCaps = false
                setTextColor(0xFFFFFFFF.toInt())
                background = if (primary) {
                    GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF00B4F0.toInt(), 0xFF7B2FF7.toInt())).apply { cornerRadius = dp(22).toFloat() }
                } else {
                    GradientDrawable().apply { setColor(0xFF1C2250.toInt()); cornerRadius = dp(22).toFloat() }
                }
                setOnClickListener { onClick() }
            }
        }
        row.addView(actionBtn("Allow", true) {
            dismissOverlay(app)
            dismissNotification(app)
            startPrompt(app, f.key, by, ACTION_ALLOW)
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
        row.addView(actionBtn("Not now", false) {
            decline(app, f.key)
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        card.addView(row)

        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            width = (app.resources.displayMetrics.widthPixels - dp(24)).coerceAtMost(dp(420))
        }
        runCatching {
            wm.addView(card, lp)
            overlayView = card
            overlayKey = f.key
        }.onFailure { LogCat.w("$TAG: overlay failed: ${it.message}") }
    }

    fun dismissOverlay(ctx: Context) {
        val app = ctx.applicationContext
        val view = overlayView ?: return
        overlayView = null
        overlayKey = null
        mainHandler.post {
            runCatching {
                (app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.removeView(view)
            }
        }
    }

    fun dismissNotification(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    /** Settings screen for a non-runtime feature. Screen capture is intentionally absent. */
    fun settingsIntent(context: Context, key: String): Intent? = when (key) {
        "all_files" -> allFilesSettingsIntent(context)
        "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:${context.packageName}"))
        "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        "install_apps" -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        "notification_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        else -> null
    }

    private fun allFilesSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            } catch (_: Exception) {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
    }
}
