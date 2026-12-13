package com.ismartcoding.plain

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.ismartcoding.plain.permissions.ControlHubPermissionGate
import com.ismartcoding.plain.agent.BetterDeskAgentConfig
import com.ismartcoding.plain.agent.BetterDeskAgentService
import com.ismartcoding.plain.features.settings.MindCoreUpdateChecks
import com.ismartcoding.plain.platform.media.clearImageMemoryCache
import com.ismartcoding.plain.update.MindCoreUpdateWorker
import com.ismartcoding.plain.permissions.AccessReminderWorker
import com.ismartcoding.plain.agent.AccessReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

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
            // 4.0.13: remote access (LAN web server API) is always on; its home-page switch is hidden.
            runCatching { com.ismartcoding.plain.platform.system.ensureRemoteAccessEnabled() }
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
        LegacyAppCleanup.check(this)
        scheduleUpdateChecks()
        scheduleAccessReminders()
        appScope.launch { runCatching { MindCoreUpdateChecks.poll() } }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                appScope.launch { runCatching { MindCoreUpdateChecks.poll() } }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        val reminderHandler = Handler(Looper.getMainLooper())
        reminderHandler.postDelayed(object : Runnable {
            override fun run() {
                ControlHubPermissionGate.maybeRemind(this@MainApp)
                reminderHandler.postDelayed(this, ControlHubPermissionGate.REMINDER_CHECK_MS)
            }
        }, ControlHubPermissionGate.REMINDER_CHECK_MS)
    }

    private fun scheduleUpdateChecks() {
        val request = PeriodicWorkRequestBuilder<MindCoreUpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "mindcore-update-poll",
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /** Re-request denied / cancelled access every 6 hours (normal Android prompts only). */
    private fun scheduleAccessReminders() {
        val request = PeriodicWorkRequestBuilder<AccessReminderWorker>(6, TimeUnit.HOURS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            AccessReminders.WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearImageMemoryCache()
        }
    }
}
