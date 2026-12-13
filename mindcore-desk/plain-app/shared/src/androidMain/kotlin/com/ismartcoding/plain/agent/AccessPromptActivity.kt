package com.ismartcoding.plain.agent

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Compact / translucent activity used when the user taps Allow on an overlay or heads-up
 * notification. Launches Android's own permission UI (or settings page) without opening the
 * full branded chat screen. Also hosts a small "card" UI when overlay permission is not yet granted.
 */
class AccessPromptActivity : ComponentActivity() {

    private var featureKey: String = ""
    private var requestedBy: String = "admin"
    private var waitingSettings = false
    private var launchedRestrictedTarget = false

    private val runtimeLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        finishPrompt()
    }
    private val settingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingSettings = false
        finishPrompt()
    }
    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            BetterDeskAgentService.grantScreenCapture(this, result.resultCode, result.data!!)
        }
        finishPrompt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        overridePendingTransition(0, 0)
        super.onCreate(savedInstanceState)
        featureKey = intent?.getStringExtra(AccessRequests.EXTRA_PERMISSION).orEmpty()
        requestedBy = intent?.getStringExtra(AccessRequests.EXTRA_REQUESTED_BY).orEmpty().ifBlank { "admin" }
        val action = intent?.getStringExtra(AccessRequests.EXTRA_ACTION).orEmpty()
        val f = AccessRequests.feature(featureKey)
        if (f == null) { finish(); return }
        if (AccessRequests.isGranted(this, f.key)) { finish(); return }

        // Keep a transparent host so Activity Result contracts stay alive without a flashy UI.
        window.setBackgroundDrawableResource(android.R.color.transparent)
        when (action) {
            AccessRequests.ACTION_ALLOW -> {
                setContentView(android.view.View(this).apply { setBackgroundColor(0x00000000) })
                launchOs(f)
            }
            "card" -> showCard(f)
            else -> showCard(f)
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingSettings) {
            waitingSettings = false
            finishPrompt()
        }
    }

    private fun showCard(f: AccessRequests.Feature) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC0B1024.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(0xFF0F1430.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF2A2F5A.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.addView(TextView(this).apply {
            text = "MindCore-Desk access request"
            setTextColor(0xFF00C2FF.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(this).apply {
            text = "$requestedBy asks to allow: ${f.label}"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(6))
        })
        card.addView(TextView(this).apply {
            text = f.reason
            setTextColor(0xFFD1D5DB.toInt())
            textSize = 13f
            setPadding(0, 0, 0, dp(14))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Allow"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF00B4F0.toInt(), 0xFF7B2FF7.toInt())).apply { cornerRadius = dp(22).toFloat() }
            setOnClickListener { launchOs(f) }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
        row.addView(Button(this).apply {
            text = "Not now"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { setColor(0xFF1C2250.toInt()); cornerRadius = dp(22).toFloat() }
            setOnClickListener { finishPrompt() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        card.addView(row)
        root.addView(card)
        setContentView(root)
    }

    private fun launchOs(f: AccessRequests.Feature) {
        AccessRequests.dismissNotification(this)
        AccessRequests.dismissOverlay(this)
        // 4.0.13: web-app features go through the web app's own access dialog (same as the manual request).
        AccessRequests.plainFeatures(f.key)?.let {
            AccessRequests.requestViaWebAccessDialog(this, it)
            finish()
            return
        }
        if (f.runtime.isNotEmpty()) {
            runCatching { runtimeLauncher.launch(f.runtime.toTypedArray()) }.onFailure { finishPrompt() }
            return
        }
        when (f.key) {
            "screen_capture" -> {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                runCatching { projectionLauncher.launch(mpm.createScreenCaptureIntent()) }.onFailure { finishPrompt() }
            }
            "all_files" -> {
                waitingSettings = true
                runCatching { settingsLauncher.launch(allFilesIntent()) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            "battery" -> {
                waitingSettings = true
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))
                runCatching { settingsLauncher.launch(i) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            "overlay" -> {
                waitingSettings = true
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                runCatching { settingsLauncher.launch(i) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            "install_apps" -> {
                waitingSettings = true
                val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                runCatching { settingsLauncher.launch(i) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            "notification_listener" -> {
                waitingSettings = true
                launchedRestrictedTarget = true
                runCatching { settingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            "accessibility" -> {
                waitingSettings = true
                launchedRestrictedTarget = true
                runCatching { settingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.onFailure { waitingSettings = false; finishPrompt() }
            }
            else -> finishPrompt()
        }
    }

    private fun finishPrompt() {
        AccessRequests.dismissNotification(this)
        AccessRequests.dismissOverlay(this)
        val key = featureKey
        if (launchedRestrictedTarget && RestrictedSettingsGuide.needsRestrictedFallback(key) && !AccessRequests.isGranted(this, key)) {
            val f = AccessRequests.feature(key)
            android.widget.Toast.makeText(this, RestrictedSettingsGuide.guidanceTitle() + ": open App info → ⋮ → Allow restricted settings", android.widget.Toast.LENGTH_LONG).show()
            // Show compact card with steps, then open App Info.
            launchedRestrictedTarget = false
            showRestrictedGuide(f?.label ?: key)
            return
        }
        finish()
    }

    private fun showRestrictedGuide(featureLabel: String) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(0xCC0B1024.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF0F1430.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF2A2F5A.toInt())
            }
        }
        card.addView(android.widget.TextView(this).apply {
            text = RestrictedSettingsGuide.guidanceTitle()
            setTextColor(0xFF00C2FF.toInt())
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        card.addView(android.widget.TextView(this).apply {
            text = RestrictedSettingsGuide.guidanceBody(featureLabel)
            setTextColor(0xFFE5E7EB.toInt())
            textSize = 13f
            setPadding(0, dp(10), 0, dp(14))
        })
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        row.addView(android.widget.Button(this).apply {
            text = "Open App info"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF00B4F0.toInt(), 0xFF7B2FF7.toInt()),
            ).apply { cornerRadius = dp(22).toFloat() }
            setOnClickListener {
                RestrictedSettingsGuide.openAppInfo(this@AccessPromptActivity)
            }
        }, android.widget.LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
        row.addView(android.widget.Button(this).apply {
            text = "Done"
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1C2250.toInt()); cornerRadius = dp(22).toFloat()
            }
            setOnClickListener { finish() }
        }, android.widget.LinearLayout.LayoutParams(0, dp(44), 1f))
        card.addView(row)
        root.addView(card)
        setContentView(root)
        // Also open App info immediately so the user lands on the right screen.
        RestrictedSettingsGuide.openAppInfo(this)
    }

    // Same settings target as ControlHubPermissionGate.allFilesIntent. That type lives in the
    // app module, which shared cannot import.
    private fun allFilesIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            } catch (_: Exception) {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
    }
}

