package com.ismartcoding.plain.permissions

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ismartcoding.plain.MindCoreBrand
import com.ismartcoding.plain.agent.AccessRequests
import com.ismartcoding.plain.agent.BetterDeskAgentService
import com.ismartcoding.plain.agent.RestrictedSettingsGuide

/**
 * MindCore-Desk access assistant.
 *
 * First launch: branded animated landing (console-login style waves + promo), then automatically
 * starts requesting needed permissions one-by-one (screen capture excluded — that waits for an
 * active remote session). Operator-pushed requests prefer overlay/heads-up; this chat screen is
 * kept for setup and when the user opens chat from a notification.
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private var promoIndex = 0
    private var promoAnimator: Runnable? = null

    private val runtimeLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onAnswered()
    }
    private val settingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingSettings = false
        onAnswered()
    }
    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            BetterDeskAgentService.grantScreenCapture(this, result.resultCode, result.data!!)
        }
        onAnswered(forceGranted = result.resultCode == Activity.RESULT_OK)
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

    override fun onDestroy() {
        promoAnimator?.let { mainHandler.removeCallbacks(it) }
        super.onDestroy()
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
        if (firstRun || reminder) {
            showLandingAndAutoStart(missing, reminder)
        } else {
            ensureChat()
            bot("${missing.size} feature${if (missing.size == 1) " is" else "s are"} still off. Starting access requests…")
            queue = missing.toMutableList()
            askCurrent()
        }
    }

    private fun showLandingAndAutoStart(missing: List<AccessRequests.Feature>, reminder: Boolean) {
        root.removeAllViews()
        chatBuilt = false
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val landing = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(0xFF070B1A.toInt())
        }

        // Animated wave bands (console-login inspired)
        val wave1 = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0x4400C2FF.toInt(), 0x227B2FF7.toInt(), 0x00D020F0.toInt()))
            alpha = 0.55f
        }
        val wave2 = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BR_TL, intArrayOf(0x337B2FF7.toInt(), 0x2200C2FF.toInt(), 0x00FFFFFF.toInt()))
            alpha = 0.4f
        }
        landing.addView(wave1, FrameLayout.LayoutParams(dp(520), dp(520)).apply { gravity = Gravity.TOP or Gravity.START; leftMargin = -dp(120); topMargin = -dp(80) })
        landing.addView(wave2, FrameLayout.LayoutParams(dp(480), dp(480)).apply { gravity = Gravity.BOTTOM or Gravity.END; rightMargin = -dp(100); bottomMargin = -dp(60) })
        animateWave(wave1, 9000L, 28f)
        animateWave(wave2, 11000L, -22f)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(56), dp(28), dp(28))
        }

        val logoId = resources.getIdentifier("mindcore_desk_logo", "drawable", packageName)
            .takeIf { it != 0 }
            ?: resources.getIdentifier("ic_launcher_foreground", "drawable", packageName)
        if (logoId != 0) {
            content.addView(ImageView(this).apply {
                setImageResource(logoId)
                adjustViewBounds = true
                maxHeight = dp(72)
            }, LinearLayout.LayoutParams(dp(160), dp(72)).apply { bottomMargin = dp(18) })
        }

        content.addView(TextView(this).apply {
            text = MindCoreBrand.PRODUCT_NAME
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        content.addView(TextView(this).apply {
            text = if (reminder) "Daily check-in" else "Welcome — setting up remote access"
            setTextColor(0xFF00C2FF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(18))
        })

        val promo = TextView(this).apply {
            setTextColor(0xFFE5E7EB.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = GradientDrawable().apply {
                setColor(0x66121A3A.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x552A2F5A.toInt())
            }
        }
        content.addView(promo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20) })
        val slides = listOf(
            "Windows, Linux, macOS, Android & iOS — one console for your fleet.",
            "Unattended access for devices you own or are authorized to administer.",
            "Operator sign-in stays on the MindCore-Desk console — not a phone password prompt.",
            "Remote screen and control only run while an admin session is active.",
        )
        promo.text = slides[0]
        promoAnimator = object : Runnable {
            override fun run() {
                promoIndex = (promoIndex + 1) % slides.size
                promo.animate().alpha(0f).setDuration(280).withEndAction {
                    promo.text = slides[promoIndex]
                    promo.animate().alpha(1f).setDuration(280).start()
                }.start()
                mainHandler.postDelayed(this, 4200)
            }
        }.also { mainHandler.postDelayed(it, 4200) }

        content.addView(TextView(this).apply {
            text = "Starting access requests automatically…\nYou can Allow or Not now on each Android prompt.\nScreen capture is only asked when an admin starts screen share."
            setTextColor(0xFF9CA3AF.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        })

        val status = TextView(this).apply {
            text = "${missing.size} to review"
            setTextColor(0xFFC4B5FD.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
        }
        content.addView(status)

        landing.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(landing)

        // Auto-start after a short branded moment (no allow-list buttons).
        mainHandler.postDelayed({
            if (isFinishing) return@postDelayed
            promoAnimator?.let { mainHandler.removeCallbacks(it) }
            ensureChat()
            bot(
                if (reminder) "Daily check-in: reviewing ${missing.size} feature${if (missing.size == 1) "" else "s"} still off."
                else "Let's finish setup. I'll ask for each permission Android needs — you choose Allow or Not now.",
            )
            queue = missing.toMutableList()
            askCurrent()
            ControlHubPermissionGate.markFirstRunDone(this)
        }, 2200)
    }

    private fun animateWave(view: View, duration: Long, dy: Float) {
        val tY = ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 0f, dy, 0f).apply {
            this.duration = duration
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
        }
        val tX = ObjectAnimator.ofFloat(view, View.TRANSLATION_X, 0f, dy * 0.6f, 0f).apply {
            this.duration = (duration * 1.15).toLong()
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }
        val a = ObjectAnimator.ofFloat(view, View.ALPHA, 0.35f, 0.65f, 0.35f).apply {
            this.duration = duration
            repeatCount = ValueAnimator.INFINITE
        }
        AnimatorSet().apply { playTogether(tY, tX, a); start() }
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
            // Should rarely appear here; prefer ScreenCaptureConsentActivity on session start.
            val mpm = getSystemService(MediaProjectionManager::class.java)
            runCatching { projectionLauncher.launch(mpm.createScreenCaptureIntent()) }.onFailure { onAnswered() }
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
