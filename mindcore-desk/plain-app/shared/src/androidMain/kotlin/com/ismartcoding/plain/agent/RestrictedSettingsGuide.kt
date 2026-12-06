package com.ismartcoding.plain.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Android "Restricted settings" (sideloaded apps): Accessibility and some other
 * sensitive toggles stay greyed out until the user opens App Info → ⋮ → Allow restricted settings.
 *
 * There is no public API to query that flag, so we guide the user after a failed grant attempt
 * for restricted capabilities (accessibility, notification listener).
 */
object RestrictedSettingsGuide {
    val RESTRICTED_KEYS = setOf("accessibility", "notification_listener")

    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openAppInfo(context: Context) {
        runCatching { context.startActivity(appInfoIntent(context)) }
    }

    fun guidanceTitle(): String = "Allow restricted settings"

    fun guidanceBody(featureLabel: String): String =
        "Android is blocking \"$featureLabel\" because this app was installed outside the Play Store.\n\n" +
            "1. On the App info screen, tap the ⋮ menu at the top-right.\n" +
            "2. Tap Allow restricted settings.\n" +
            "3. Return here and tap Allow again to finish granting $featureLabel."

    fun needsRestrictedFallback(key: String): Boolean = key in RESTRICTED_KEYS
}
