package com.ismartcoding.plain.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles Allow / Not now / Open chat actions from the access-request heads-up notification
 * without requiring the user to open the main MindCore-Desk UI first.
 */
class AccessRequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val key = intent?.getStringExtra(AccessRequests.EXTRA_PERMISSION).orEmpty()
        val by = intent?.getStringExtra(AccessRequests.EXTRA_REQUESTED_BY).orEmpty().ifBlank { "admin" }
        val action = intent?.getStringExtra(AccessRequests.EXTRA_ACTION).orEmpty()
        when (action) {
            AccessRequests.ACTION_ALLOW -> {
                AccessRequests.dismissOverlay(app)
                AccessRequests.dismissNotification(app)
                if (key == "screen_capture") {
                    ScreenCaptureConsentActivity.prompt(app)
                } else {
                    AccessRequests.startPrompt(app, key, by, AccessRequests.ACTION_ALLOW)
                }
            }
            AccessRequests.ACTION_DECLINE -> AccessRequests.decline(app, key)
            AccessRequests.ACTION_CHAT -> AccessRequests.openChat(app, key, by)
            else -> Unit
        }
    }
}
