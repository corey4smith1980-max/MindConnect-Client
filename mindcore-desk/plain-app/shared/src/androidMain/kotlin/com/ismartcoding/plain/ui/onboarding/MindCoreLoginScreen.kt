package com.ismartcoding.plain.ui.onboarding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ismartcoding.plain.MindCoreBrand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

// Colors and motion copied from the MindCore-Desk console login (css/mindcore-brand.css).
private val McNavy = Color(0xFF070B1A)
private val McPromoBg = Color(0xFF050916)
private val McMainBg = Color(0xFF0B1024)
private val McGradient = listOf(Color(0xFF1E90FF), Color(0xFF22D3EE), Color(0xFF8B5CF6), Color(0xFFD946EF), Color(0xFF22C55E), Color(0xFFA3E635))
private val McTextGradient = listOf(Color(0xFF22D3EE), Color(0xFF4C8DFF), Color(0xFFA855F7), Color(0xFFD946EF), Color(0xFF22D3EE))
private val McTitleGradient = listOf(Color.White, Color(0xFFBFE8FF), Color(0xFFE3C6FF), Color(0xFFC9FFD9))
private val McInputBg = Color(0xBF090E20)
private val McInputBorder = Color(0x8C5D6AA8)

private data class Slide(val image: String, val title: String, val body: String)

private val SLIDES = listOf(
    Slide("mc_login_splash", "MindCore-Desk is free", "Open-source remote desktop — no seat licences, no lock-in. Host it yourself."),
    Slide("mc_login_waves", "Remote support you control", "Connect to endpoints from your own console. Your sessions stay on your infrastructure."),
    Slide("mc_login_splash_alt", "Security built in", "Operator authentication, session controls, and server attestation when you need proof."),
    Slide("mc_login_waves_alt", "Windows, Linux, macOS, Android & iOS", "One console for agents across desktop and mobile. iOS app support is on the roadmap for Professional and Enterprise."),
)

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
private fun rememberDrawableBitmap(name: String): ImageBitmap? {
    val ctx = LocalContext.current
    return remember(name) {
        runCatching {
            val id = ctx.resources.getIdentifier(name, "drawable", ctx.packageName)
            if (id == 0) null else BitmapFactory.decodeResource(ctx.resources, id)?.asImageBitmap()
        }.getOrNull()
    }
}

/** First screen of the app: MindCore-Desk console sign-in (same design as the web panel login). */
@Composable
fun MindCoreLoginScreen(onSignedIn: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var username by rememberSaveable { mutableStateOf(MindCoreConsoleAuth.lastUsername(app)) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var rememberMe by rememberSaveable { mutableStateOf(true) }
    var totpStep by remember { mutableStateOf(false) }
    var useRecovery by remember { mutableStateOf(false) }
    var totpCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var console by rememberSaveable { mutableStateOf(MindCoreConsoleAuth.consoleUrl(app)) }
    var editConsole by remember { mutableStateOf(false) }

    BackHandler { context.findActivity()?.moveTaskToBack(true) }

    fun handle(r: MindCoreConsoleAuth.LoginResult) {
        when (r) {
            is MindCoreConsoleAuth.LoginResult.Success -> { password = ""; totpCode = ""; onSignedIn() }
            is MindCoreConsoleAuth.LoginResult.TotpRequired -> { password = ""; totpStep = true; error = "" }
            is MindCoreConsoleAuth.LoginResult.Failed -> error = r.message
        }
    }

    fun submitLogin() {
        if (busy) return
        if (username.isBlank() || password.isEmpty()) { error = "Please enter your username and password."; return }
        busy = true; error = ""
        scope.launch {
            handle(MindCoreConsoleAuth.login(app, console, username, password, rememberMe))
            busy = false
        }
    }

    fun submitTotp() {
        if (busy) return
        if (!useRecovery && totpCode.trim().length != 6) { error = "Enter the 6-digit code from your authenticator app."; return }
        if (useRecovery && totpCode.isBlank()) { error = "Enter one of your recovery codes."; return }
        busy = true; error = ""
        scope.launch {
            handle(MindCoreConsoleAuth.verifyTotp(app, username, totpCode, useRecovery))
            busy = false
        }
    }

    val t = rememberInfiniteTransition(label = "mc-login")
    val flow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "flow")
    val floatY by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "float")
    val glow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glow")
    val aurora by t.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "aurora")

    Box(
        Modifier
            .fillMaxSize()
            .background(McNavy)
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding(),
        ) {
            PromoPanel(Modifier.fillMaxWidth().height(320.dp))
            // login-main: deep navy with a drifting aurora and the flowing gradient edge
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(McMainBg)
                    .clipToBounds(),
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val dx = (aurora - 0.5f) * size.width * 0.11f
                    val dy = (aurora - 0.5f) * size.height * 0.08f
                    drawCircle(Brush.radialGradient(listOf(Color(0x381E90FF), Color.Transparent), center = Offset(size.width * 0.2f + dx, size.height * 0.25f + dy), radius = size.width * 0.55f), radius = size.width * 0.55f, center = Offset(size.width * 0.2f + dx, size.height * 0.25f + dy))
                    drawCircle(Brush.radialGradient(listOf(Color(0x33A855F7), Color.Transparent), center = Offset(size.width * 0.8f - dx, size.height * 0.7f - dy), radius = size.width * 0.5f), radius = size.width * 0.5f, center = Offset(size.width * 0.8f - dx, size.height * 0.7f - dy))
                    drawCircle(Brush.radialGradient(listOf(Color(0x2422C55E), Color.Transparent), center = Offset(size.width * 0.4f + dx, size.height * 0.95f), radius = size.width * 0.4f), radius = size.width * 0.4f, center = Offset(size.width * 0.4f + dx, size.height * 0.95f))
                    val shift = flow * size.width
                    drawRect(Brush.horizontalGradient(McGradient, startX = -shift, endX = size.width * 2 - shift, tileMode = TileMode.Mirror), size = androidx.compose.ui.geometry.Size(size.width, 2.dp.toPx()))
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        // login-logo: icon with glow pulse + float, gradient wordmark
                        val logo = rememberDrawableBitmap("mc_login_logo")
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp)) {
                            Canvas(Modifier.size(120.dp)) {
                                val a = 0.35f + 0.3f * glow
                                drawCircle(Brush.radialGradient(listOf(Color(0xFF4C8DFF).copy(alpha = a), Color(0xFFA855F7).copy(alpha = a * 0.5f), Color.Transparent)), radius = size.minDimension / 2)
                            }
                            if (logo != null) {
                                Image(
                                    bitmap = logo,
                                    contentDescription = MindCoreBrand.PRODUCT_NAME,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(92.dp).graphicsLayer { translationY = -4.dp.toPx() * floatY },
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = MindCoreBrand.PRODUCT_NAME,
                            style = TextStyle(
                                brush = Brush.linearGradient(McTextGradient, start = Offset(-flow * 600f, 0f), end = Offset(600f - flow * 600f, 0f), tileMode = TileMode.Mirror),
                                fontSize = 30.sp,
                                fontWeight = FontWeight.ExtraBold,
                            ),
                        )
                        Spacer(Modifier.height(18.dp))
                        Text(if (totpStep) "Two-Factor Authentication" else "Sign In", color = Color(0xFFE6EAFF), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (totpStep) (if (useRecovery) "Enter one of your recovery codes" else "Enter the 6-digit code from your authenticator app") else "Sign in to MindCore-Desk Console",
                            color = Color(0xFFA6B0D4),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp, bottom = 20.dp),
                        )

                        if (error.isNotEmpty()) {
                            Text(
                                text = error,
                                color = Color(0xFFFCA5A5),
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0x33EF4444), RoundedCornerShape(8.dp))
                                    .border(1.dp, Color(0x66EF4444), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                            Spacer(Modifier.height(14.dp))
                        }

                        if (!totpStep) {
                            FieldLabel("Username")
                            McField(value = username, onChange = { username = it }, placeholder = "Enter your username", keyboard = KeyboardType.Text)
                            Spacer(Modifier.height(14.dp))
                            FieldLabel("Password")
                            McField(
                                value = password,
                                onChange = { password = it },
                                placeholder = "Enter your password",
                                keyboard = KeyboardType.Password,
                                visual = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                trailing = {
                                    TextButton(onClick = { showPassword = !showPassword }) {
                                        Text(if (showPassword) "Hide" else "Show", color = Color(0xFFA6B0D4), fontSize = 13.sp)
                                    }
                                },
                            )
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = rememberMe,
                                    onCheckedChange = { rememberMe = it },
                                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF4C8DFF), uncheckedColor = Color(0xFF8590B8)),
                                )
                                Text("Remember me", color = Color(0xFFC7CEEA), fontSize = 14.sp)
                            }
                            Spacer(Modifier.height(12.dp))
                            GradientButton(label = "Login", busy = busy, flow = flow) { submitLogin() }
                        } else {
                            FieldLabel(if (useRecovery) "Recovery code" else "Authentication code")
                            McField(
                                value = totpCode,
                                onChange = { v -> totpCode = if (useRecovery) v.take(64) else v.filter { it.isDigit() }.take(6) },
                                placeholder = if (useRecovery) "xxxx-xxxx" else "000000",
                                keyboard = if (useRecovery) KeyboardType.Text else KeyboardType.NumberPassword,
                            )
                            Spacer(Modifier.height(16.dp))
                            GradientButton(label = "Verify", busy = busy, flow = flow) { submitTotp() }
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { totpStep = false; totpCode = ""; error = "" }) { Text("Back", color = Color(0xFFA6B0D4)) }
                                TextButton(onClick = { useRecovery = !useRecovery; totpCode = ""; error = "" }) {
                                    Text(if (useRecovery) "Use authenticator code" else "Use a recovery code", color = Color(0xFF7AA2FF))
                                }
                            }
                        }

                        Spacer(Modifier.height(22.dp))
                        if (editConsole) {
                            FieldLabel("Console address")
                            McField(value = console, onChange = { console = it }, placeholder = MindCoreConsoleAuth.DEFAULT_CONSOLE, keyboard = KeyboardType.Uri)
                            TextButton(onClick = { console = MindCoreConsoleAuth.normalize(console); editConsole = false }) { Text("Done", color = Color(0xFF7AA2FF)) }
                        } else {
                            Text(
                                text = "Console: " + MindCoreConsoleAuth.normalize(console).removePrefix("https://").removePrefix("http://") + "  ·  Change",
                                color = Color(0xFF8590B8),
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.clickable(enabled = !busy && !totpStep) { editConsole = true }.padding(4.dp),
                            )
                        }
                        Text(
                            text = MindCoreBrand.PRODUCT_NAME + " · " + MindCoreBrand.CREDITS_LINE,
                            color = Color(0xFF8590B8),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                        )
                        Text(
                            text = "This phone stays connected to MindCore-Desk in the background whether or not you are signed in here.",
                            color = Color(0xFF6B7499),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, color = Color(0xFFC7CEEA), fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
}

@Composable
private fun McField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardType,
    visual: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(placeholder, color = Color(0xFF6B7499)) },
        visualTransformation = visual,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        trailingIcon = trailing,
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedContainerColor = McInputBg,
            unfocusedContainerColor = McInputBg,
            focusedBorderColor = Color(0xFF4C8DFF),
            unfocusedBorderColor = McInputBorder,
            cursorColor = Color(0xFF22D3EE),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun GradientButton(label: String, busy: Boolean, flow: Float, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.horizontalGradient(McGradient, startX = -flow * 800f, endX = 1600f - flow * 800f, tileMode = TileMode.Mirror))
            .clickable(enabled = !busy, onClick = onClick),
    ) {
        if (busy) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        } else {
            Text("→  $label", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PromoPanel(modifier: Modifier) {
    val images = SLIDES.map { rememberDrawableBitmap(it.image) }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(7000)
            index = (index + 1) % SLIDES.size
        }
    }
    val t = rememberInfiniteTransition(label = "promo")
    val bar by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bar")
    Box(modifier.background(McPromoBg).clipToBounds()) {
        Crossfade(targetState = index, animationSpec = tween(900), label = "slide") { i ->
            val kenBurns = remember(i) { Animatable(0f) }
            LaunchedEffect(i) { kenBurns.animateTo(1f, tween(16000, easing = FastOutSlowInEasing)) }
            Box(Modifier.fillMaxSize()) {
                images[i]?.let { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            val s = 1.02f + 0.06f * kenBurns.value
                            scaleX = s
                            scaleY = s
                            translationY = -0.01f * size.height * kenBurns.value
                        },
                    )
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color(0x0D050916), 0.52f to Color(0x2E050916), 1f to Color(0xD1050916)),
                    ),
                )
            }
        }
        WaveLayer(Modifier.fillMaxSize())
        Column(Modifier.align(Alignment.BottomStart).padding(start = 24.dp, end = 24.dp, bottom = 36.dp)) {
            Box(
                Modifier
                    .width(72.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Brush.horizontalGradient(McGradient, startX = -bar * 150f, endX = 300f - bar * 150f, tileMode = TileMode.Mirror)),
            )
            Spacer(Modifier.height(16.dp))
            Crossfade(targetState = index, animationSpec = tween(600), label = "copy") { i ->
                Column {
                    Text(
                        SLIDES[i].title,
                        style = TextStyle(brush = Brush.linearGradient(McTitleGradient), fontSize = 24.sp, fontWeight = FontWeight.Bold),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(SLIDES[i].body, color = Color(0xE6E5E7EB), fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SLIDES.indices.forEach { i ->
                Box(
                    Modifier
                        .size(if (i == index) 10.dp else 8.dp)
                        .clip(CircleShape)
                        .background(if (i == index) Brush.horizontalGradient(McGradient) else Brush.horizontalGradient(listOf(Color(0x66FFFFFF), Color(0x66FFFFFF))))
                        .clickable { index = i },
                )
            }
        }
    }
}

/** The flowing neon waves and drifting particles over the splash picture (mc-wave-layer). */
@Composable
private fun WaveLayer(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "waves")
    val d1 by t.animateFloat(0f, 1f, infiniteRepeatable(tween(22000, easing = LinearEasing)), label = "d1")
    val d2 by t.animateFloat(1f, 0f, infiniteRepeatable(tween(30000, easing = LinearEasing)), label = "d2")
    val d3 by t.animateFloat(0f, 1f, infiniteRepeatable(tween(38000, easing = LinearEasing)), label = "d3")
    val b1 by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b1")
    val b2 by t.animateFloat(0f, 1f, infiniteRepeatable(tween(4500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b2")
    val b3 by t.animateFloat(0f, 1f, infiniteRepeatable(tween(5500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b3")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(40000, easing = LinearEasing)), label = "particles")
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun wave(phase: Float, bob: Float, centerFrac: Float, amp: Float, colors: List<Color>, stroke: Float, alpha: Float, invert: Boolean) {
            val path = Path()
            val cy = h * centerFrac - bob * 10.dp.toPx()
            val a = amp * (1f + 0.08f * bob)
            val wl = w * 0.5f
            var x = 0f
            var first = true
            while (x <= w + 8f) {
                val s = sin(((x / wl) + phase * 2f) * 2f * PI.toFloat())
                val y = cy + (if (invert) -s else s) * a
                if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
                x += 6f
            }
            drawPath(
                path,
                brush = Brush.horizontalGradient(colors, startX = -phase * w, endX = w - phase * w, tileMode = TileMode.Repeated),
                alpha = alpha,
                style = Stroke(width = stroke.dp.toPx()),
            )
        }
        val g1 = listOf(Color(0xFF1E90FF), Color(0xFF22D3EE), Color(0xFF8B5CF6), Color(0xFF22C55E), Color(0xFF1E90FF))
        wave(d1, b1, 0.62f, h * 0.09f, g1, 2.2f, 0.55f, false)
        wave(d1, b1, 0.66f, h * 0.07f, g1, 1.2f, 0.38f, false)
        wave(d2, b2, 0.68f, h * 0.10f, listOf(Color(0xFF22C55E), Color(0xFF22D3EE), Color(0xFF22C55E)), 1.8f, 0.4f, true)
        wave(d3, b3, 0.52f, h * 0.07f, listOf(Color(0xFFD946EF), Color(0xFF4C8DFF), Color(0xFFD946EF)), 1.4f, 0.28f, false)
        // drifting particles
        val layers = listOf(
            Triple(150.dp.toPx(), Color(0xE67DD3FC), 300f),
            Triple(120.dp.toPx(), Color(0xCCC4B5FD), 200f),
            Triple(180.dp.toPx(), Color(0xBF86EFAC), 150f),
        )
        layers.forEachIndexed { li, (tile, color, travel) ->
            val off = (p * travel.dp.toPx()) % tile
            var yy = -tile + (tile - off)
            while (yy < h + tile) {
                var xx = (li * 37f) % tile
                while (xx < w) {
                    drawCircle(color, radius = (0.9f + li * 0.15f).dp.toPx(), center = Offset(xx + (li + 1) * 13f, yy + (li + 1) * 17f), alpha = 0.7f)
                    xx += tile
                }
                yy += tile
            }
        }
    }
}
