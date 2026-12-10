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
    BackHandler { context.findActivity()?.moveTaskToBack(true) }

    val t = rememberInfiniteTransition(label = "mc-start")
    val flow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "flow")
    val floatY by t.animateFloat(0f, 1f, infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "float")
    val glow by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glow")

    // Full-screen neon animation as the background; the start content floats on top of it.
    Box(
        Modifier
            .fillMaxSize()
            .background(McNavy)
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        PromoPanel(Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66070B1F), Color(0xAA070B1F), Color(0x66070B1F)))))
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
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
                Spacer(Modifier.height(10.dp))
                Text(
                    "Secure remote support for this device",
                    color = Color(0xFFC9D1F5),
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(28.dp))
                GradientButton(label = "START", busy = false, flow = flow) { onSignedIn() }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "This phone stays connected to MindCore-Desk in the background. Access requests use the normal Android prompts.",
                    color = Color(0xFF9AA3C7),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(text = MindCoreBrand.CREDITS_LINE, color = Color(0xFF6B7499), fontSize = 11.sp, textAlign = TextAlign.Center)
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
