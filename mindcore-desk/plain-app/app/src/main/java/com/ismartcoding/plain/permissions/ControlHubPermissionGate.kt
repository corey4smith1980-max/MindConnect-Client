package com.ismartcoding.plain.permissions

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager

object ControlHubPermissionGate {
    const val PREFS = "control_hub_permissions"
    const val KEY_FIRST_RUN_DONE = "first_run_sequence_done"
    const val KEY_LAST_REMINDER_MS = "last_reminder_ms"
    /** Automatic access reminder: at most ONE per day (was every 10-15 minutes). */
    const val REMINDER_INTERVAL_MS = 24 * 60 * 60 * 1000L
    /** How often the app checks whether the daily reminder is due (the 24 h limit is enforced by the timestamp). */
    const val REMINDER_CHECK_MS = 60 * 60 * 1000L

    val runtimePermissions: List<String> = buildList {
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.WRITE_CONTACTS)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.WRITE_CALL_LOG)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    }

    fun isGranted(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun missingRuntime(context: Context): List<String> = runtimePermissions.filterNot { isGranted(context, it) }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
    }

    fun isIgnoringBattery(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        return enabled.split(":").any { it.contains(context.packageName) }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { info ->
            val id = info.resolveInfo?.serviceInfo?.let { ComponentName(it.packageName, it.name).flattenToString() }
            id?.startsWith(context.packageName) == true
        }
    }

    fun missingSpecial(context: Context): List<String> = buildList {
        if (!hasAllFilesAccess()) add("all_files")
        if (!isIgnoringBattery(context)) add("battery")
        if (!canDrawOverlays(context)) add("overlay")
        if (!isNotificationListenerEnabled(context)) add("notification_listener")
        if (!isAccessibilityEnabled(context)) add("accessibility")
    }

    fun hasOutstanding(context: Context): Boolean {
        // Screen capture is asked for when a session starts, so it never triggers the daily reminder.
        return com.ismartcoding.plain.agent.AccessRequests.missing(context).any { it.key != "screen_capture" }
    }

    fun markReminded(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_REMINDER_MS, System.currentTimeMillis()).apply()
    }

    fun isFirstRunDone(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FIRST_RUN_DONE, false)
    }

    fun markFirstRunDone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_FIRST_RUN_DONE, true).apply()
    }

    fun shouldBlockDashboard(context: Context): Boolean = !isFirstRunDone(context)

    fun maybeRemind(context: Context) {
        if (!hasOutstanding(context)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_REMINDER_MS, 0)
        val now = System.currentTimeMillis()
        if (now - last < REMINDER_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_REMINDER_MS, now).apply()
        val intent = Intent(context, ControlHubPermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            putExtra(ControlHubPermissionActivity.EXTRA_REMINDER, true)
        }
        runCatching { context.startActivity(intent) }
    }

    fun allFilesIntent(context: Context): Intent {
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
