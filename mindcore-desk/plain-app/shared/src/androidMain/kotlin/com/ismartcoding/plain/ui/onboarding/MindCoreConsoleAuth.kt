package com.ismartcoding.plain.ui.onboarding

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * MindCore-Desk console sign-in for the app's first screen.
 *
 * Uses the same flow as the web panel login page: GET /login (CSRF token + cookie), then
 * POST /api/auth/login with X-CSRF-Token, then (if enabled) POST /api/auth/totp/verify.
 * The password is never stored. Only the resulting console session cookie is kept, encrypted
 * with an AES-256-GCM key that lives in the Android Keystore (never leaves the device).
 * The unattended agent (CDAP, relay, web tunnel) does not depend on this sign-in.
 */
object MindCoreConsoleAuth {
    const val DEFAULT_CONSOLE = "https://quqsmaqyvbnpovki8t2k.mindcore.network"
    private const val PREFS = "mindcore_console_auth"
    private const val KEY_ALIAS = "mindcore_console_session_v1"
    private const val K_CONSOLE = "console"
    private const val K_USER = "username"
    private const val K_IV = "session_iv"
    private const val K_CT = "session_ct"
    private const val K_FP = "fingerprint"
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private const val UA = "MindCore-Desk-Android"

    sealed class LoginResult {
        object Success : LoginResult()
        object TotpRequired : LoginResult()
        data class Failed(val message: String) : LoginResult()
    }

    private class MemJar : CookieJar {
        val store = LinkedHashMap<String, Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(store) { cookies.forEach { store[it.name] = it } }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(store) { store.values.filter { it.matches(url) } }
        fun header(): String = synchronized(store) { store.values.joinToString("; ") { it.name + "=" + it.value } }
    }

    @Volatile private var pendingJar: MemJar? = null
    @Volatile private var pendingCsrf: String = ""
    @Volatile private var pendingBase: String = ""

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun consoleUrl(ctx: Context): String = prefs(ctx).getString(K_CONSOLE, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_CONSOLE
    fun lastUsername(ctx: Context): String = prefs(ctx).getString(K_USER, "") ?: ""
    fun isSignedIn(ctx: Context): Boolean = prefs(ctx).contains(K_CT)

    fun signOut(ctx: Context) {
        prefs(ctx).edit().remove(K_IV).remove(K_CT).apply()
    }

    fun normalize(url: String): String {
        var u = url.trim().trimEnd('/')
        if (u.isEmpty()) u = DEFAULT_CONSOLE
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u
        return u
    }

    private fun client(jar: CookieJar): OkHttpClient = OkHttpClient.Builder()
        .cookieJar(jar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun fingerprint(ctx: Context): String {
        val p = prefs(ctx)
        p.getString(K_FP, null)?.let { return it }
        val fp = "mindcore-apk-" + UUID.randomUUID().toString()
        p.edit().putString(K_FP, fp).apply()
        return fp
    }

    private fun errorOf(text: String, code: Int): String {
        val data = runCatching { JSONObject(text) }.getOrNull()
        val msg = data?.optString("error").orEmpty().ifBlank { data?.optString("message").orEmpty() }
        return msg.ifBlank { if (code == 429) "Too many attempts. Please wait and try again." else "Sign-in failed (HTTP $code)." }
    }

    suspend fun login(ctx: Context, console: String, username: String, password: String, remember: Boolean): LoginResult = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalize(console)
            val jar = MemJar()
            val http = client(jar)
            val page = http.newCall(
                Request.Builder().url("$base/login").header("Accept", "text/html").header("User-Agent", UA).build(),
            ).execute().use { it.body.string() }
            val csrf = Regex("csrfToken:\\s*'([0-9a-fA-F]+)'").find(page)?.groupValues?.get(1)
                ?: return@runCatching LoginResult.Failed("Could not open the MindCore-Desk console sign-in at $base.")
            val body = JSONObject()
                .put("username", username.trim())
                .put("password", password)
                .put("remember", remember)
                .put("clientFingerprint", fingerprint(ctx))
                .toString()
            val resp = http.newCall(
                Request.Builder().url("$base/api/auth/login")
                    .post(body.toRequestBody(JSON))
                    .header("X-CSRF-Token", csrf)
                    .header("Origin", base)
                    .header("Referer", "$base/login")
                    .header("Accept", "application/json")
                    .header("User-Agent", UA)
                    .build(),
            ).execute()
            val code = resp.code
            val text = resp.use { it.body.string() }
            if (code !in 200..299) return@runCatching LoginResult.Failed(errorOf(text, code))
            val data = runCatching { JSONObject(text) }.getOrNull()
            if (data != null && data.optBoolean("totpRequired", false)) {
                pendingJar = jar
                pendingCsrf = csrf
                pendingBase = base
                return@runCatching LoginResult.TotpRequired
            }
            if (data != null && data.has("success") && !data.optBoolean("success")) {
                return@runCatching LoginResult.Failed(errorOf(text, code))
            }
            finish(ctx, base, username, jar)
        }.getOrElse { LoginResult.Failed("Network error: could not reach the MindCore-Desk console.") }
    }

    suspend fun verifyTotp(ctx: Context, username: String, codeOrRecovery: String, recovery: Boolean): LoginResult = withContext(Dispatchers.IO) {
        runCatching {
            val jar = pendingJar ?: return@runCatching LoginResult.Failed("Your sign-in expired. Please sign in again.")
            val base = pendingBase
            val http = client(jar)
            val body = JSONObject().apply {
                if (recovery) put("recoveryCode", codeOrRecovery.trim()) else put("code", codeOrRecovery.trim())
                put("clientFingerprint", fingerprint(ctx))
            }.toString()
            val resp = http.newCall(
                Request.Builder().url("$base/api/auth/totp/verify")
                    .post(body.toRequestBody(JSON))
                    .header("X-CSRF-Token", pendingCsrf)
                    .header("Origin", base)
                    .header("Referer", "$base/login")
                    .header("Accept", "application/json")
                    .header("User-Agent", UA)
                    .build(),
            ).execute()
            val code = resp.code
            val text = resp.use { it.body.string() }
            if (code !in 200..299) return@runCatching LoginResult.Failed(errorOf(text, code))
            val data = runCatching { JSONObject(text) }.getOrNull()
            if (data != null && data.has("success") && !data.optBoolean("success")) {
                return@runCatching LoginResult.Failed(errorOf(text, code))
            }
            finish(ctx, base, username, jar)
        }.getOrElse { LoginResult.Failed("Network error: could not reach the MindCore-Desk console.") }
    }

    private fun finish(ctx: Context, base: String, username: String, jar: MemJar): LoginResult {
        val cookie = jar.header()
        if (cookie.isBlank()) return LoginResult.Failed("Signed in, but the console did not return a session.")
        val code = authzStatus(base, cookie)
        if (code == 401 || code == 403) return LoginResult.Failed("This account cannot open the MindCore-Desk console.")
        save(ctx, base, username.trim(), cookie)
        pendingJar = null
        pendingCsrf = ""
        pendingBase = ""
        return LoginResult.Success
    }

    private fun authzStatus(base: String, cookie: String): Int = runCatching {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).followRedirects(false).build()
            .newCall(
                Request.Builder().url("$base/api/plainapp/web-authz")
                    .header("Cookie", cookie)
                    .header("Accept", "application/json")
                    .header("User-Agent", UA)
                    .build(),
            ).execute().use { it.code }
    }.getOrDefault(-1)

    /** true = session valid, false = server rejected it (signed out), null = could not check (offline). */
    suspend fun validate(ctx: Context): Boolean? = withContext(Dispatchers.IO) {
        val cookie = load(ctx) ?: return@withContext false
        when (authzStatus(consoleUrl(ctx), cookie)) {
            200 -> true
            401, 403 -> { signOut(ctx); false }
            else -> null
        }
    }

    // ---------------------------------------------------------------- encrypted session storage
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return kg.generateKey()
    }

    private fun save(ctx: Context, base: String, username: String, cookie: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(cookie.toByteArray(Charsets.UTF_8))
        prefs(ctx).edit()
            .putString(K_CONSOLE, base)
            .putString(K_USER, username)
            .putString(K_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(K_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .apply()
    }

    private fun load(ctx: Context): String? = runCatching {
        val p = prefs(ctx)
        val iv = Base64.decode(p.getString(K_IV, null) ?: return null, Base64.NO_WRAP)
        val ct = Base64.decode(p.getString(K_CT, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()
}
