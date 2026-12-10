package com.ismartcoding.plain.ui.onboarding

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ismartcoding.plain.MindCoreBrand
import com.ismartcoding.plain.agent.AccessReminders
import com.ismartcoding.plain.agent.AccessRequests
import kotlinx.coroutines.delay

private const val PREFS = "control_hub_permissions"
private const val KEY_FIRST_RUN_DONE = "first_run_sequence_done"

private val slides = listOf(
    "Windows, Linux, macOS, Android & iOS — one console for your fleet.",
    "Unattended access for devices you own or are authorized to administer.",
    "Operator sign-in stays on the MindCore-Desk console — not a phone password prompt.",
    "Remote screen and control only run while an admin session is active.",
)

/**
 * Walks the missing access list with Android's own dialogs / Settings pages, one at a time.
 * The user decides each one. Runtime permissions that Android refuses without showing a dialog
 * (denied twice before) are collected and the app's App info page is opened once at the end.
 */
private class PermissionQueue {
    val items = mutableListOf<AccessRequests.Feature>()
    var index = 0
    var launchedAt = 0L
    var silentlyDenied = false
    var appInfoOpened = false
    var launchRuntime: (Array<String>) -> Unit = {}
    var launchSettings: (Intent) -> Unit = {}
    lateinit var itemsContext: Context

    fun onRuntimeResult() {
        val f = items.getOrNull(index)
        if (f != null && !AccessRequests.isGranted(itemsContext, f.key) && SystemClock.elapsedRealtime() - launchedAt < 350) {
            silentlyDenied = true
        }
        advance(index + 1)
    }

    fun advance(from: Int) {
        var i = from
        while (i < items.size) {
            index = i
            val feature = items[i]
            if (!AccessRequests.isGranted(itemsContext, feature.key)) {
                if (feature.runtime.isNotEmpty()) {
                    launchedAt = SystemClock.elapsedRealtime()
                    if (runCatching { launchRuntime(feature.runtime.toTypedArray()) }.isSuccess) return
                } else {
                    val intent = AccessRequests.settingsIntent(itemsContext, feature.key)
                    if (intent != null && runCatching { launchSettings(intent) }.isSuccess) return
                }
            }
            i++
        }
        index = items.size
        if (silentlyDenied && !appInfoOpened) {
            appInfoOpened = true
            val info = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + itemsContext.packageName))
            runCatching { launchSettings(info) }
        }
    }
}

/**
 * First screen of MindCore-Desk: console sign-in (same design as the web panel login).
 * After sign-in: first-run welcome + access setup, then access re-requests every 6 hours
 * for anything still denied or cancelled. The background agent (unattended access) runs
 * independently of this screen, before and after sign-in.
 */
@Composable
actual fun MindCorePostInstallLanding() {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val startPrefs = remember { appContext.getSharedPreferences("mindcore_start", Context.MODE_PRIVATE) }
    var started by remember { mutableStateOf(startPrefs.getBoolean("started", false)) }

    // Access requests start right away on first launch; START only enters the main screen.
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
        AccessSetup(appContext)
        if (!started) {
            MindCoreLoginScreen(onSignedIn = {
                startPrefs.edit().putBoolean("started", true).apply()
                started = true
            })
        }
    }
}

@Composable
private fun AccessSetup(appContext: Context) {
    val queue = remember { PermissionQueue().also { it.itemsContext = appContext } }
    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { queue.onRuntimeResult() }
    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { if (queue.index < queue.items.size) queue.advance(queue.index + 1) }
    queue.launchRuntime = { runtimeLauncher.launch(it) }
    queue.launchSettings = { settingsLauncher.launch(it) }

    var visible by remember { mutableStateOf(false) }
    var pendingCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(appContext) {
        while (true) {
            val missing = AccessRequests.setupMissing(appContext)
            if (missing.isEmpty()) {
                if (!isLandingDone(appContext)) markLandingDone(appContext)
            } else {
                val firstRun = !isLandingDone(appContext)
                if (firstRun || AccessReminders.isDue(appContext)) {
                    AccessReminders.markAsked(appContext)
                    if (firstRun) {
                        pendingCount = missing.size
                        visible = true
                        delay(2200)
                        visible = false
                        markLandingDone(appContext)
                    }
                    queue.items.clear()
                    queue.items.addAll(missing)
                    queue.silentlyDenied = false
                    queue.appInfoOpened = false
                    queue.advance(0)
                }
            }
            delay(60_000)
        }
    }

    if (visible) LandingBody(pendingCount)
}

@Composable
private fun LandingBody(missingCount: Int) {
    val drift = rememberInfiniteTransition(label = "landing")
    val wave by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Reverse),
        label = "wave",
    )
    var promo by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(4200)
            promo = (promo + 1) % slides.size
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF070B1A)),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 24.dp)
                .size(280.dp)
                .graphicsLayer {
                    translationX = -48.dp.toPx() + wave * 36.dp.toPx()
                    translationY = wave * 28.dp.toPx()
                }
                .background(
                    Brush.linearGradient(listOf(Color(0x6600C2FF), Color(0x227B2FF7), Color.Transparent)),
                    RoundedCornerShape(percent = 50),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(260.dp)
                .graphicsLayer {
                    translationX = wave * -24.dp.toPx()
                    translationY = 20.dp.toPx() - wave * 22.dp.toPx()
                }
                .background(
                    Brush.linearGradient(listOf(Color(0x447B2FF7), Color(0x2200C2FF), Color.Transparent)),
                    RoundedCornerShape(percent = 50),
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(36.dp))
            Text(
                text = MindCoreBrand.PRODUCT_NAME,
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Welcome — setting up remote access",
                color = Color(0xFF00C2FF),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
            )
            Crossfade(targetState = promo, animationSpec = tween(280), label = "promo") { index ->
                Text(
                    text = slides[index],
                    color = Color(0xFFE5E7EB),
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x66121A3A), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
            }
            Text(
                text = "Starting access requests automatically.\nYou can Allow or Not now on each Android prompt.\nAnything you skip is asked again every 6 hours.\nScreen capture is only asked when an admin starts screen share.",
                color = Color(0xFF9CA3AF),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(
                text = "$missingCount to review",
                color = Color(0xFFC4B5FD),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp, bottom = 24.dp),
            )
        }
    }
}

private fun isLandingDone(context: Context): Boolean {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FIRST_RUN_DONE, false)
}

private fun markLandingDone(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean(KEY_FIRST_RUN_DONE, true)
        .apply()
}
