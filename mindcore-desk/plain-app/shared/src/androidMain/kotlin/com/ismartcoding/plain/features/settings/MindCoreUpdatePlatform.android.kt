package com.ismartcoding.plain.features.settings

import com.ismartcoding.plain.Prefs
import com.ismartcoding.plain.appContext
import com.ismartcoding.plain.features.PackageHelper
import com.ismartcoding.plain.lib.coIO
import com.ismartcoding.plain.lib.logcat.LogCat
import com.ismartcoding.plain.models.UpdateInfo
import com.ismartcoding.plain.platform.system.PackageInstallSession
import com.ismartcoding.plain.preferences.PrefKeys
import com.ismartcoding.plain.ui.app.MainViewModel
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal actual object MindCoreUpdatePlatform {
    private const val TAG = "MindCoreUpdate"
    private const val MANIFEST_URL = "https://mindcore.network/downloads/latest.json"

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadLock = AtomicBoolean(false)
    private val revision = AtomicLong(0)
    @Volatile private var downloadJob: Job? = null
    @Volatile private var cancelRequested = false

    actual suspend fun check(automatic: Boolean): String {
        return try {
            val req = Request.Builder()
                .url(MANIFEST_URL)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .build()
            val body = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("manifest HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            if (body.isBlank()) return "UP_TO_DATE"
            val obj = json.parseToJsonElement(body).jsonObject
            val remoteCode = obj["versionCode"]?.jsonPrimitive?.longOrNull ?: 0L
            val remoteName = obj["versionName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val apkUrl = obj["apkUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val changelog = obj["changelog"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val sha256 = obj["sha256"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
            val publishedAt = obj["publishedAt"]?.jsonPrimitive?.contentOrNull
                ?: obj["publishDate"]?.jsonPrimitive?.contentOrNull
                ?: java.time.Instant.now().toString()
            if (apkUrl.isBlank() || remoteCode <= 0L) return "UP_TO_DATE"

            val pkg = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val localCode = pkg.longVersionCode
            if (remoteCode <= localCode) return "UP_TO_DATE"

            val info = UpdateInfo(
                newVersion = remoteName.ifBlank { remoteCode.toString() },
                checkUpdateTime = System.currentTimeMillis(),
                publishDate = publishedAt,
                log = buildString {
                    append(changelog.ifBlank { "MindCore-Desk $remoteName is available." })
                    if (sha256.isNotBlank()) {
                        append("\n\nSHA-256: ")
                        append(sha256)
                    }
                },
                downloadUrl = apkUrl,
                size = size,
                downloadedApkPath = "",
            )
            Prefs.set(PrefKeys.UPDATE_INFO, info)
            Prefs.set(PrefKeys.APP_UPDATE_AVAILABLE, true)
            "AVAILABLE"
        } catch (e: Exception) {
            LogCat.e("$TAG: check failed: ${e.message}")
            throw e
        }
    }

    actual fun startDownload() {
        if (!downloadLock.compareAndSet(false, true)) return
        cancelRequested = false
        downloadJob = coIO {
            try {
                val info = Prefs.updateInfo.value
                val url = info.downloadUrl
                if (url.isBlank()) error("No update download URL")
                val shaExpected = Regex("SHA-256:\\s*([A-Fa-f0-9]{64})")
                    .find(info.log)?.groupValues?.getOrNull(1)
                    ?.lowercase()
                val destDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                val dest = File(destDir, "MindCore-Desk-update.apk")
                if (dest.exists()) dest.delete()

                val req = Request.Builder().url(url).header("Accept", "application/vnd.android.package-archive").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("APK HTTP ${resp.code}")
                    val total = resp.body?.contentLength()?.takeIf { it > 0 } ?: info.size
                    val body = resp.body ?: error("empty APK body")
                    var read = 0L
                    var lastPct = -1
                    body.byteStream().use { input ->
                        dest.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelRequested) {
                                    dest.delete()
                                    publish(AppUpdateDownloadStatus.IDLE, 0, "")
                                    return@coIO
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
                }

                if (shaExpected != null) {
                    val actual = sha256Of(dest)
                    if (actual != shaExpected) {
                        dest.delete()
                        error("SHA-256 mismatch (expected $shaExpected, got $actual)")
                    }
                }

                publish(AppUpdateDownloadStatus.COMPLETED, 100, dest.absolutePath)
                Prefs.set(
                    PrefKeys.UPDATE_INFO,
                    info.copy(downloadedApkPath = dest.absolutePath, size = dest.length()),
                )
                installApk(dest)
            } catch (e: Exception) {
                LogCat.e("$TAG: download failed: ${e.message}")
                publish(AppUpdateDownloadStatus.FAILED, 0, "", e.message ?: "download failed")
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

    private fun installApk(file: File) {
        try {
            PackageInstallSession.write(listOf(file))
        } catch (e: Exception) {
            LogCat.w("$TAG: PackageInstaller session failed (${e.message}); falling back to ACTION_VIEW")
            try {
                if (MainViewModel::installAppUpdate.isInitialized) {
                    MainViewModel.installAppUpdate(file.absolutePath)
                } else {
                    PackageHelper.install(appContext, file)
                }
            } catch (e2: Exception) {
                LogCat.e("$TAG: install fallback failed: ${e2.message}")
            }
        }
    }
}
