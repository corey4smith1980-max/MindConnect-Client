package com.ismartcoding.plain.permissions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ismartcoding.plain.MindCoreBrand
import com.ismartcoding.plain.agent.AccessRequests
import com.ismartcoding.plain.agent.RestrictedSettingsGuide

/**
 * MindCore-Desk access assistant.
 *
 * Setup chat for permissions that are still off. Screen capture is not requested here — that
 * waits for an active remote session. Operator-pushed requests prefer overlay/heads-up.
 */
class ControlHubPermissionActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var actions: LinearLayout
    private var chatBuilt = false
    private var queue: MutableList<AccessRequests.Feature> = mutableListOf()
    private var current: AccessRequests.Feature? = null
    private var waitingSettings = false
    private var launchedRestrictedTarget = false

    private val runtimeLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onAnswered()
    }
    private val settingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingSettings = false
        onAnswered()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        if (waitingSettings) {
            waitingSettings = false
            onAnswered()
        }
    }

    private fun handle(intent: Intent?) {
        val key = intent?.getStringExtra(AccessRequests.EXTRA_PERMISSION)
        if (!key.isNullOrBlank()) {
            ensureChat()
            AccessRequests.dismissNotification(this)
            AccessRequests.dismissOverlay(this)
            val f = AccessRequests.feature(key)
            if (f == null) { bot("This request is not available on this Android version."); offerDone(); return }
            val by = intent?.getStringExtra(AccessRequests.EXTRA_REQUESTED_BY).orEmpty().ifBlank { "admin" }
            if (AccessRequests.isGranted(this, f.key)) {
                bot("Your admin console ($by) asked for ${f.label}. It is already allowed, nothing to do.")
                offerDone()
                return
            }
            queue = mutableListOf(f)
            bot("Your admin console ($by) is asking you to allow: ${f.label}.\n\n${f.reason}")
            askCurrent()
            return
        }

        val missing = AccessRequests.setupMissing(this)
        if (missing.isEmpty()) {
            ControlHubPermissionGate.markFirstRunDone(this)
            ensureChat()
            bot("Everything is set up. Your admin console can use ${MindCoreBrand.PRODUCT_NAME} features.")
            offerDone()
            return
        }

        val reminder = intent?.getBooleanExtra(EXTRA_REMINDER, false) == true
        val firstRun = !ControlHubPermissionGate.isFirstRunDone(this)
        ensureChat()
        bot(
            when {
                reminder -> "Daily check-in: reviewing ${missing.size} feature${if (missing.size == 1) "" else "s"} still off."
                firstRun -> "Let's finish setup. I'll ask for each permission Android needs — you choose Allow or Not now. Screen capture is only asked when an admin starts screen share."
                else -> "${missing.size} feature${if (missing.size == 1) " is" else "s are"} still off. Starting access requests…"
            },
        )
        queue = missing.toMutableList()
        askCurrent()
        if (firstRun) ControlHubPermissionGate.markFirstRunDone(this)
    }

    private fun ensureChat() {
        if (chatBuilt) return
        chatBuilt = true
        root.removeAllViews()
        root.addView(buildChatUi())
    }

    private fun askCurrent() {
        ensureChat()
        val f = queue.firstOrNull()
        current = f
        if (f == null) {
            val left = AccessRequests.setupMissing(this).size
            bot(if (left == 0) "All done. Thanks!" else "That's it for now. $left feature${if (left == 1) "" else "s"} still off; your admin can request them later.")
            offerDone()
            return
        }
        if (messages.childCount > 1) bot("${f.label}: ${f.reason}")
        setActions(
            "Allow" to { user("Allow ${f.label}"); launch(f) },
            "Not now" to {
                user("Not now")
                queue.removeAt(0)
                askCurrent()
            },
        )
    }

    private fun launch(f: AccessRequests.Feature) {
        setActions()
        // 4.0.13: web-app features use the web app's own access dialog, same as the manual per-feature request.
        AccessRequests.plainFeatures(f.key)?.let {
            AccessRequests.requestViaWebAccessDialog(this, it)
            onAnswered()
            return
        }
        if (f.runtime.isNotEmpty()) {
            runCatching { runtimeLauncher.launch(f.runtime.toTypedArray()) }.onFailure { onAnswered() }
            return
        }
        val intent: Intent? = when (f.key) {
            "all_files" -> ControlHubPermissionGate.allFilesIntent(this)
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            "notification_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).also { launchedRestrictedTarget = true }
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).also { launchedRestrictedTarget = true }
            else -> null
        }
        if (f.key == "screen_capture") {
            onAnswered()
            return
        }
        if (intent == null) { onAnswered(); return }
        if (f.key == "accessibility") bot("In the list, open ${MindCoreBrand.PRODUCT_NAME} and turn it on, then come back here.")
        waitingSettings = true
        runCatching { settingsLauncher.launch(intent) }.onFailure { waitingSettings = false; onAnswered() }
    }

    private fun onAnswered(forceGranted: Boolean = false) {
        val f = current ?: return
        current = null
        val ok = forceGranted || AccessRequests.isGranted(this, f.key)
        if (!ok && launchedRestrictedTarget && RestrictedSettingsGuide.needsRestrictedFallback(f.key)) {
            launchedRestrictedTarget = false
            bot(RestrictedSettingsGuide.guidanceBody(f.label))
            setActions(
                "Open App info" to {
                    user("Open App info")
                    RestrictedSettingsGuide.openAppInfo(this)
                    // Keep this feature first in the queue so Allow can be retried after App info.
                    if (queue.isEmpty() || queue[0] != f) queue.add(0, f)
                    askCurrent()
                },
                "Not now" to {
                    user("Not now")
                    if (queue.isNotEmpty() && queue[0] == f) queue.removeAt(0)
                    askCurrent()
                },
            )
            return
        }
        launchedRestrictedTarget = false
        bot(if (ok) "✓ ${f.label} is allowed." else "${f.label} is still off. You can allow it when the admin asks again.")
        if (queue.isNotEmpty() && queue[0] == f) queue.removeAt(0)
        askCurrent()
    }

    private fun offerDone() {
        setActions(
            "☕ Buy me a coffee" to { user("Buy me a coffee"); showCoffee() },
            "Done" to { finishChat() },
        )
    }

    private fun finishChat() {
        ControlHubPermissionGate.markFirstRunDone(this)
        finish()
    }

    private fun showCoffee() {
        bot("Support ${MindCoreBrand.PRODUCT_NAME}:")
        val row = HorizontalScrollView(this)
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        MindCoreBrand.COFFEE_WALLETS.forEach { w ->
            wrap.addView(Button(this).apply {
                text = "${w.symbol} · ${w.network}"
                isAllCaps = false
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply { setColor(0xFF1C2250.toInt()); cornerRadius = dp(18).toFloat() }
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(w.symbol, w.address))
                    Toast.makeText(this@ControlHubPermissionActivity, "${w.symbol} address copied", Toast.LENGTH_SHORT).show()
                    bot("${w.symbol} (${w.network}):\n${w.address}")
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { rightMargin = dp(8) })
        }
        row.addView(wrap)
        messages.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        offerDone()
    }

    private fun buildChatUi(): View {
        val density = resources.displayMetrics.density
        fun d(v: Int) = (v * density).toInt()
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1024.toInt())
            setPadding(0, d(24), 0, 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(16), d(8), d(16), d(8))
        }
        header.addView(TextView(this).apply {
            text = MindCoreBrand.PRODUCT_NAME
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        })
        outer.addView(header)
        scroll = ScrollView(this).apply { isFillViewport = true }
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(14), d(8), d(14), d(8))
        }
        scroll.addView(messages)
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(12), d(10), d(12), d(16))
        }
        outer.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return outer
    }

    private fun bubble(text: String, mine: Boolean): TextView {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = if (!mine) {
                GradientDrawable().apply {
                    setColor(0xFF161B3A.toInt())
                    cornerRadii = floatArrayOf(dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(4).toFloat(), dp(4).toFloat())
                }
            } else {
                GradientDrawable().apply {
                    setColor(0xFF1C2250.toInt())
                    cornerRadii = floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat())
                }
            }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
            gravity = if (mine) Gravity.END else Gravity.START
            if (mine) leftMargin = dp(48) else rightMargin = dp(48)
        }
        messages.addView(tv, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun bot(text: String) { bubble(text, mine = false) }
    private fun user(text: String) { bubble(text, mine = true) }

    private fun setActions(vararg items: Pair<String, () -> Unit>) {
        actions.removeAllViews()
        items.forEach { (label, onClick) ->
            actions.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF00B4F0.toInt(), 0xFF7B2FF7.toInt(), 0xFFC020E8.toInt())).apply { cornerRadius = dp(22).toFloat() }
                setPadding(dp(18), 0, dp(18), 0)
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { rightMargin = dp(8) })
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_REMINDER = "reminder"
    }
}
