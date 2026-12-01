package com.ismartcoding.plain.permissions

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import com.ismartcoding.plain.agent.BetterDeskAgentService

/**
 * Full-screen gate shown before the dashboard on first launch.
 * Requests every Control Hub permission one after another; a grant immediately
 * starts the next prompt. Denied / ignored steps are retried every 10 minutes.
 */
class ControlHubPermissionActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var detail: TextView
    private var steps: MutableList<Step> = mutableListOf()
    private var index = 0
    private var reminder = false
    private var waitingSpecial = false
    private var requestedScreenCapture = false

    private val runtimeLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        advance("Runtime permission ${if (granted) "granted" else "not granted"}")
    }

    private val specialLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        waitingSpecial = false
        advance("Returned from system settings")
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            BetterDeskAgentService.grantScreenCapture(this, result.resultCode, result.data!!)
        }
        requestedScreenCapture = true
        advance("Screen capture prompt finished")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reminder = intent.getBooleanExtra(EXTRA_REMINDER, false)
        status = TextView(this).apply {
            textSize = 22f
            setPadding(48, 48, 48, 16)
            setTextColor(0xFFFFFFFF.toInt())
        }
        detail = TextView(this).apply {
            textSize = 16f
            setPadding(48, 0, 48, 24)
            setTextColor(0xFFCBD5E1.toInt())
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1024.toInt())
            gravity = Gravity.CENTER_HORIZONTAL
            addView(status)
            addView(detail)
            addView(ProgressBar(this@ControlHubPermissionActivity).apply {
                isIndeterminate = true
            })
        }
        setContentView(root)
        steps = buildSteps().toMutableList()
        if (steps.isEmpty()) {
            finishGate()
            return
        }
        status.text = if (reminder) "MindCore-Desk needs remaining access" else "MindCore-Desk setup"
        detail.text = "Grant each permission when it appears. The next one opens as soon as you allow this one."
        window.decorView.post { launchCurrent() }
    }

    override fun onResume() {
        super.onResume()
        if (waitingSpecial) {
            waitingSpecial = false
            advance("Returned to MindCore-Desk")
        }
    }

    private fun buildSteps(): List<Step> {
        val list = mutableListOf<Step>()
        ControlHubPermissionGate.missingRuntime(this).forEach { perm ->
            // Background location must come after fine location is granted.
            if (perm == Manifest.permission.ACCESS_BACKGROUND_LOCATION) {
                list.add(Step("Location all the time", "Needed so the agent can stay reachable.", StepKind.Runtime(perm)))
            } else {
                list.add(Step(labelFor(perm), "Required for Control Hub (files, SMS, calls, media, or device status).", StepKind.Runtime(perm)))
            }
        }
        if (!ControlHubPermissionGate.hasAllFilesAccess()) {
            list.add(Step("All files access", "Lets Control Hub browse and transfer files on this device.", StepKind.Special(ControlHubPermissionGate.allFilesIntent(this))))
        }
        if (!ControlHubPermissionGate.isIgnoringBattery(this)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))
            list.add(Step("Battery exemption", "Stops Android from killing the agent in the background.", StepKind.Special(intent)))
        }
        if (!ControlHubPermissionGate.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            list.add(Step("Display over other apps", "Needed for remote assistance overlays.", StepKind.Special(intent)))
        }
        if (!ControlHubPermissionGate.isNotificationListenerEnabled(this)) {
            list.add(Step("Notification access", "Lets Control Hub stream notifications.", StepKind.Special(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))))
        }
        if (!ControlHubPermissionGate.isAccessibilityEnabled(this)) {
            list.add(Step("Accessibility service", "Needed for remote input and automation.", StepKind.Special(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))))
        }
        if (!requestedScreenCapture) {
            list.add(Step("Screen capture", "Needed for Control Hub screen mirror.", StepKind.ScreenCapture))
        }
        return list
    }

    private fun launchCurrent() {
        if (index >= steps.size) {
            finishGate()
            return
        }
        val step = steps[index]
        status.text = "Permission ${index + 1} of ${steps.size}"
        detail.text = "${step.title}\n\n${step.reason}"
        when (val kind = step.kind) {
            is StepKind.Runtime -> {
                if (ControlHubPermissionGate.isGranted(this, kind.permission)) {
                    advance("Already granted")
                    return
                }
                runtimeLauncher.launch(kind.permission)
            }
            is StepKind.Special -> {
                waitingSpecial = true
                runCatching { specialLauncher.launch(kind.intent) }
                    .onFailure { advance("Could not open settings: ${it.message}") }
            }
            is StepKind.ScreenCapture -> {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                runCatching { projectionLauncher.launch(mpm.createScreenCaptureIntent()) }
                    .onFailure { advance("Could not open screen capture: ${it.message}") }
            }
        }
    }

    private fun advance(note: String) {
        index += 1
        if (index >= steps.size) {
            finishGate()
        } else {
            detail.append("\n$note")
            window.decorView.post { launchCurrent() }
        }
    }

    private fun finishGate() {
        ControlHubPermissionGate.markFirstRunDone(this)
        finish()
    }

    private fun labelFor(permission: String): String = when (permission) {
        Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS -> "SMS"
        Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS -> "Contacts"
        Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG -> "Call log"
        Manifest.permission.CALL_PHONE -> "Phone calls"
        Manifest.permission.READ_PHONE_STATE -> "Phone state"
        Manifest.permission.CAMERA -> "Camera"
        Manifest.permission.RECORD_AUDIO -> "Microphone"
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION -> "Location"
        Manifest.permission.ACCESS_BACKGROUND_LOCATION -> "Location all the time"
        Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
        Manifest.permission.READ_MEDIA_IMAGES -> "Photos"
        Manifest.permission.READ_MEDIA_VIDEO -> "Videos"
        Manifest.permission.READ_MEDIA_AUDIO -> "Audio files"
        Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE -> "Storage"
        Manifest.permission.BLUETOOTH_CONNECT -> "Nearby devices"
        else -> permission.substringAfterLast('.')
    }

    data class Step(val title: String, val reason: String, val kind: StepKind)
    sealed class StepKind {
        data class Runtime(val permission: String) : StepKind()
        data class Special(val intent: Intent) : StepKind()
        data object ScreenCapture : StepKind()
    }

    companion object {
        const val EXTRA_REMINDER = "reminder"
    }
}
