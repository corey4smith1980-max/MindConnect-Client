package com.ismartcoding.plain.permissions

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
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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

/**
 * MindCore-Desk access assistant: the phone user's access screen, rebuilt as a chat.
 *
 * Shown (1) once on first launch, (2) by the once-a-day automatic reminder while features are still off, and
 * (3) when the admin console sends an on-demand feature-access request. Nothing is granted silently: every
 * "Allow" opens Android's own permission prompt or settings page, and the user can always answer "Not now".
 */
class ControlHubPermissionActivity : ComponentActivity() {

    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var actions: LinearLayout
    private var queue: MutableList<AccessRequests.Feature> = mutableListOf()
    private var current: AccessRequests.Feature? = null
    private var waitingSettings = false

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
        setContentView(buildUi())
        bot("Hi, I'm the ${MindCoreBrand.PRODUCT_NAME} access assistant. I only ask for what your admin console needs, and you decide every time.")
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
            AccessRequests.dismissNotification(this)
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
        val missing = AccessRequests.missing(this)
        if (missing.isEmpty()) {
            bot("Everything is set up. Your admin console can use all ${MindCoreBrand.PRODUCT_NAME} features.")
            offerDone()
            return
        }
        val reminder = intent?.getBooleanExtra(EXTRA_REMINDER, false) == true
        bot(
            (if (reminder) "Daily check-in: " else "Let's set up ${MindCoreBrand.PRODUCT_NAME}. ") +
                "${missing.size} feature${if (missing.size == 1) " is" else "s are"} still off:\n• " +
                missing.joinToString("\n• ") { it.label },
        )
        setActions(
            "Allow one by one" to {
                user("Allow one by one")
                queue = missing.toMutableList()
                askCurrent()
            },
            (if (reminder) "Not now (ask tomorrow)" else "Later") to {
                user("Not now")
                bot("No problem. I'll ask again at most once a day. Your admin can also send a request when a feature is needed.")
                finishChat()
            },
        )
    }

    private fun askCurrent() {
        val f = queue.firstOrNull()
        current = f
        if (f == null) {
            val left = AccessRequests.missing(this).size
            bot(if (left == 0) "All done. Thanks!" else "That's it for now. $left feature${if (left == 1) "" else "s"} still off; you can allow them later.")
            offerDone()
            return
        }
        if (queue.size > 0 && messages.childCount > 2) bot("${f.label}: ${f.reason}")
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
            "notification_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            else -> null
        }
        if (f.key == "screen_capture") {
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

    private fun showCoffee() {
        bot("Thanks for supporting ${MindCoreBrand.PRODUCT_NAME}! Tap a wallet to copy its address.")
        MindCoreBrand.COFFEE_WALLETS.forEach { w ->
            val text = "${w.symbol} · ${w.network}\n${if (w.hasAddress) w.address else MindCoreBrand.ADDRESS_PLACEHOLDER}"
            val v = bubble(text, mine = false, small = true)
            if (w.hasAddress) v.setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("${w.symbol} address", w.address))
                Toast.makeText(this, "${w.symbol} address copied", Toast.LENGTH_SHORT).show()
            }
        }
        bot(MindCoreBrand.CREDITS_LINE + " · " + MindCoreBrand.WEBSITE)
        setActions("Done" to { finishChat() })
    }

    private fun finishChat() {
        ControlHubPermissionGate.markFirstRunDone(this)
        ControlHubPermissionGate.markReminded(this)
        finish()
    }

    // ------------------------------------------------------------------ UI
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1024.toInt())
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF0B1024.toInt(), 0xFF2A1466.toInt(), 0xFF4B1580.toInt()))
        }
        val logoId = resources.getIdentifier("mindcore_desk_logo", "drawable", packageName)
        val iconId = resources.getIdentifier("app_icon", "drawable", packageName)
        if (logoId != 0) {
            header.addView(ImageView(this).apply {
                setImageResource(logoId)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_START
                contentDescription = MindCoreBrand.PRODUCT_NAME
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        } else if (iconId != 0) {
            header.addView(ImageView(this).apply { setImageResource(iconId) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
            addView(TextView(this@ControlHubPermissionActivity).apply {
                text = MindCoreBrand.PRODUCT_NAME
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFFFFFFF.toInt())
            })
            addView(TextView(this@ControlHubPermissionActivity).apply {
                text = "Access assistant · online"
                textSize = 12f
                setTextColor(0xFF9CE7FF.toInt())
            })
        })
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        scroll = ScrollView(this).apply { addView(messages); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(14))
        }
        root.addView(HorizontalScrollView(this).apply {
            setBackgroundColor(0xFF111735.toInt())
            addView(actions)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun bubble(text: String, mine: Boolean, small: Boolean = false): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = if (small) 13f else 15f
            setTextColor(0xFFF1F5F9.toInt())
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextIsSelectable(false)
            background = if (mine) {
                GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF00A8E8.toInt(), 0xFF8A2BE2.toInt())).apply {
                    cornerRadii = floatArrayOf(dp(18).toFloat(), dp(18).toFloat(), dp(4).toFloat(), dp(4).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat())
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

    companion object {
        const val EXTRA_REMINDER = "reminder"
    }
}
