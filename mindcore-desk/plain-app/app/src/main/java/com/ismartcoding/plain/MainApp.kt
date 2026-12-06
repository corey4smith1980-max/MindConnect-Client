package com.ismartcoding.plain

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.ismartcoding.plain.permissions.ControlHubPermissionActivity
import com.ismartcoding.plain.permissions.ControlHubPermissionGate
import com.ismartcoding.plain.agent.BetterDeskAgentConfig
import com.ismartcoding.plain.agent.BetterDeskAgentService
import com.ismartcoding.plain.platform.media.clearImageMemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MainApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        setAppContext(this, buildChannel = BuildConfig.CHANNEL)
        CrashHandler.install(this)
        NetworkMonitor.init(this)
        initializeApp()
        // Unattended Control Hub: operator already signed into MindCore-Desk console.
        // Do not require Plain password / approve-on-phone for the web tunnel.
        appScope.launch {
            runCatching {
                if (Prefs.loginRequireApproval.value) {
                    Prefs.setLoginRequireApproval(false)
                }
            }
        }
        BetterDeskAgentConfig.configure(
            idServer = BuildConfig.BETTERDESK_ID_SERVER,
            idPort = BuildConfig.BETTERDESK_ID_PORT,
            relayServer = BuildConfig.BETTERDESK_RELAY_SERVER,
            relayPort = BuildConfig.BETTERDESK_RELAY_PORT,
            apiUrl = BuildConfig.BETTERDESK_API_URL,
            cdapWsUrl = BuildConfig.BETTERDESK_CDAP_WS_URL,
            serverPublicKey = BuildConfig.BETTERDESK_SERVER_KEY,
            appVersion = BuildConfig.VERSION_NAME,
            fallbackHost = BuildConfig.BETTERDESK_FALLBACK_HOST,
            serverLocked = BuildConfig.BETTERDESK_LOCK_SERVER,
            lanOptionEnabled = BuildConfig.BETTERDESK_LAN_OPTION,
        )
        BetterDeskAgentService.start(this)
        val reminderHandler = Handler(Looper.getMainLooper())
        reminderHandler.postDelayed(object : Runnable {
            override fun run() {
                ControlHubPermissionGate.maybeRemind(this@MainApp)
                reminderHandler.postDelayed(this, ControlHubPermissionGate.REMINDER_CHECK_MS)
            }
        }, ControlHubPermissionGate.REMINDER_CHECK_MS)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is ControlHubPermissionActivity) return
                if (activity.javaClass.name.contains("AccessPromptActivity")) return
                if (ControlHubPermissionGate.shouldBlockDashboard(activity)) {
                    activity.startActivity(Intent(activity, ControlHubPermissionActivity::class.java))
                }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearImageMemoryCache()
        }
    }
}
