package com.ismartcoding.plain.features.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.ismartcoding.plain.Prefs
import com.ismartcoding.plain.appContext
import com.ismartcoding.plain.features.PackageHelper
import com.ismartcoding.plain.lib.coIO
import com.ismartcoding.plain.lib.logcat.LogCat
import com.ismartcoding.plain.models.UpdateInfo
import com.ismartcoding.plain.platform.system.PackageInstallSession
import com.ismartcoding.plain.preferences.PrefKeys
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal actual object MindCoreUpdatePlatform {
    private const val TAG = "MindCoreUpdate"
    private const val MANIFEST_URL = "https://mindcore.network/downloads/latest.json"
    private const val PREFS = "mindcore_updates"
    private const val KEY_PUSH_ID = "last_push_id"
    private const val KEY_PROMPTED_INSTALL = "install_permission_prompted"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val downloadLock = AtomicBoolean(false)
    private val revision = AtomicLong(0)
    private val lastAutomaticCheckMs = AtomicLong(0)
    @Volatile private var downloadJob: Job? = null
    @Volatile private var cancelRequested = false
    @Volatile private var active: Manifest? = null

    actual suspend fun check(automatic: Boolean): String = try {
        if (automatic) {
            val now = System.currentTimeMillis()
            if (now - lastAutomaticCheckMs.get() < 20_000L) return "NOT_DUE"
            lastAutomaticCheckMs.set(now)
        }
        val manifest = fetchManifest()
        val localCode = localVersionCode()
        if (manifest.pushId.isNotBlank()) rememberPushId(manifest.pushId)
        if (manifest.versionCode <= localCode || manifest.apkUrl.isBlank()) {
            if (!downloadLock.get()) publish(AppUpdateDownloadStatus.IDLE, 0, "")
            return "UP_TO_DATE"
        }

        active = manifest
        val info = UpdateInfo(
            newVersion = manifest.versionName.ifBlank { manifest.versionCode.toString() },
            checkUpdateTime = System.currentTimeMillis(),
            publishDate = manifest.publishedAt.ifBlank { java.time.Instant.now().toString() },
            log = buildString {
                append(manifest.changelog.ifBlank { "MindCore-Desk ${manifest.versionName} is available." })
                if (manifest.sha256.isNotBlank()) {
                    append("\n\nSHA-256: ")
                    append(manifest.sha256)
                }
            },
            downloadUrl = manifest.apkUrl,
            size = manifest.size,
            downloadedApkPath = "",
        )
        runCatching { Prefs.set(PrefKeys.UPDATE_INFO, info) }
            .onFailure { error ->
                LogCat.e("$TAG: could not persist update info: ${error.message}")
                Prefs.updateInfo.value = info
            }
        runCatching { Prefs.set(PrefKeys.APP_UPDATE_AVAILABLE, true) }
            .onFailure { Prefs.appUpdateAvailable.value = true }
        startDownload()
        "AVAILABLE"
    } catch (e: Exception) {
        LogCat.e("$TAG: check failed: ${e.message}")
        publish(AppUpdateDownloadStatus.FAILED, 0, "", e.message ?: e.toString())
        throw e
    }

    suspend fun poll(): String = check(automatic = true)

    actual fun startDownload() {
        val manifest = active ?: return
        if (!downloadLock.compareAndSet(false, true)) return
        cancelRequested = false
        downloadJob = coIO {
            val partial = File(File(appContext.cacheDir, "updates").apply { mkdirs() }, "MindCore-Desk-update.apk.partial")
            try {
                downloadTo(manifest, partial)
                if (manifest.size > 0 && partial.length() != manifest.size) {
                    partial.delete()
                    error("Downloaded ${partial.length()} bytes, manifest size is ${manifest.size}")
                }
                if (manifest.sha256.isNotBlank()) {
                    val actual = sha256Of(partial)
                    if (!actual.equals(manifest.sha256, ignoreCase = true)) {
                        partial.delete()
                        error("SHA-256 mismatch (expected ${manifest.sha256}, got $actual)")
                    }
                }
                val info = Prefs.updateInfo.value
                publish(AppUpdateDownloadStatus.COMPLETED, 100, partial.absolutePath)
                runCatching {
                    Prefs.set(PrefKeys.UPDATE_INFO, info.copy(downloadedApkPath = partial.absolutePath, size = partial.length()))
                }.onFailure { Prefs.updateInfo.value = info.copy(downloadedApkPath = partial.absolutePath, size = partial.length()) }
                installApk(partial)
            } catch (e: Exception) {
                LogCat.e("$TAG: download failed: ${e.message}")
                publish(AppUpdateDownloadStatus.FAILED, 0, partial.absolutePath, e.message ?: e.toString())
            } finally {
                downloadLock.set(false)
            }
        }
    }

    actual fun cancelDownload() {
        cancelRequested = true
        downloadJob?.cancel()
        downloadLock.set(false)
        coIO { publish(AppUpdateDownloadStatus.IDLE, 0, "") }
    }

    private suspend fun downloadTo(manifest: Manifest, dest: File) {
        var offset = if (dest.exists()) dest.length() else 0L
        if (manifest.size > 0 && offset > manifest.size) {
            dest.delete()
            offset = 0L
        }
        // Already fully downloaded (e.g. an earlier install attempt failed): verify and install without re-requesting.
        if (manifest.size > 0 && offset == manifest.size) return
        val conn = open(manifest.apkUrl, if (offset > 0) offset else null)
        try {
            val code = conn.responseCode
            if (code == 416 && offset > 0) return
            if (code == HttpURLConnection.HTTP_OK && offset > 0) {
                dest.delete()
                offset = 0L
            } else if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                val detail = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(180)
                error("APK HTTP $code from ${manifest.apkUrl}${if (detail.isBlank()) "" else ": $detail"}")
            }
            val append = code == HttpURLConnection.HTTP_PARTIAL && offset > 0
            val total = manifest.size.takeIf { it > 0 }
                ?: (conn.contentLengthLong.takeIf { it > 0 }?.let { if (append) it + offset else it } ?: 0L)
            var read = offset
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(dest, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelRequested) {
                            publish(AppUpdateDownloadStatus.IDLE, 0, "")
                            error("Download cancelled")
                        }
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        read += n
                        val pct = if (total > 0) ((read * 100) / total).toInt().coerceIn(0, 99) else 0
                        if (pct != lastPct) {
                            lastPct = pct
                            publish(AppUpdateDownloadStatus.DOWNLOADING, pct, dest.absolutePath)
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchManifest(): Manifest {
        val conn = open(MANIFEST_URL, null)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("manifest HTTP $code from $MANIFEST_URL${if (text.isBlank()) "" else ": ${text.take(180)}"}")
            }
            if (text.isBlank()) error("manifest from $MANIFEST_URL was empty")
            return parseManifest(text)
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.startsWith("manifest ")) throw e
            throw IllegalStateException("Update check failed for $MANIFEST_URL: ${e.javaClass.simpleName}: $msg", e)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, rangeStart: Long?): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 120_000
            useCaches = false
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "MindCore-Desk")
            if (rangeStart != null && rangeStart > 0) setRequestProperty("Range", "bytes=$rangeStart-")
        }
        conn.connect()
        return conn
    }

    private fun parseManifest(text: String): Manifest {
        val obj = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw IllegalStateException("Update manifest was not valid JSON: ${e.message}", e)
        }
        return Manifest(
            versionCode = obj.long("versionCode"),
            versionName = obj.text("versionName"),
            apkUrl = obj.text("apkUrl"),
            sha256 = obj.text("sha256"),
            size = obj.long("size"),
            changelog = obj.text("changelog"),
            publishedAt = obj.text("publishedAt").ifBlank { obj.text("publishDate") },
            pushId = obj.text("pushId"),
            mandatory = obj["mandatory"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !appContext.packageManager.canRequestPackageInstalls()) {
            val prefs = appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_PROMPTED_INSTALL, false)) {
                prefs.edit().putBoolean(KEY_PROMPTED_INSTALL, true).apply()
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${appContext.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { appContext.startActivity(intent) }
                    .onFailure { LogCat.e("$TAG: could not open install permission settings: ${it.message}") }
            }
            throw IllegalStateException("Allow MindCore-Desk under Install unknown apps. The update is downloaded and will install after that permission is on.")
        }
        try {
            PackageInstallSession.write(listOf(file))
        } catch (e: Exception) {
            LogCat.w("$TAG: PackageInstaller session failed (${e.message}); falling back to ACTION_VIEW")
            PackageHelper.install(appContext, file)
        }
    }

    private fun localVersionCode(): Long {
        val pkg = if (Build.VERSION.SDK_INT >= 33) {
            appContext.packageManager.getPackageInfo(
                appContext.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }
        return pkg.longVersionCode
    }

    private fun rememberPushId(pushId: String) {
        appContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_PUSH_ID, pushId).apply()
    }

    private suspend fun publish(status: AppUpdateDownloadStatus, progress: Int, path: String, error: String = "") {
        AppUpdateDownloads.apply(
            AppUpdateDownload(
                coreId = "mindcore",
                taskId = "apk",
                revision = revision.incrementAndGet(),
                status = status,
                progress = progress,
                filePath = path,
                error = error,
            )
        )
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun JsonObject.text(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    private fun JsonObject.long(key: String): Long =
        this[key]?.jsonPrimitive?.longOrNull ?: this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L

    private data class Manifest(
        val versionCode: Long,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val size: Long,
        val changelog: String,
        val publishedAt: String,
        val pushId: String,
        val mandatory: Boolean,
    )
}

object MindCoreUpdateChecks {
    suspend fun poll() = MindCoreUpdatePlatform.poll()
}
