package com.carriez.flutter_hbb

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Dial *#*#66266#*#* to put the launcher icon back.
 * Force-stop disables this receiver until the app is started again. If the
 * icon is hidden, the recovery is to reinstall.
 */
class ShowLauncherReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        LauncherVisibility.setHidden(context, false)
    }
}

object LauncherVisibility {
    private const val ALIAS = "com.carriez.flutter_hbb.Launcher"

    fun setHidden(context: Context, hidden: Boolean) {
        val component = ComponentName(context.packageName, ALIAS)
        context.packageManager.setComponentEnabledSetting(
            component,
            if (hidden) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            },
            PackageManager.DONT_KILL_APP
        )
    }

    fun isHidden(context: Context): Boolean {
        val component = ComponentName(context.packageName, ALIAS)
        return context.packageManager.getComponentEnabledSetting(component) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }
}
