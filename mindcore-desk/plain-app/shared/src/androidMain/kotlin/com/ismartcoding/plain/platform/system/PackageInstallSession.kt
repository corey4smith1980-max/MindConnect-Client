package com.ismartcoding.plain.platform.system

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.ismartcoding.plain.appContext
import java.io.File
import java.io.FileInputStream

internal object PackageInstallSession {
    fun write(apks: List<File>) {
        // 4.0.14: if "Install unknown apps" is off, send the normal MindCore-Desk Grant-access request first.
        // Android still shows its own install confirmation; nothing is bypassed.
        if (!runCatching { appContext.packageManager.canRequestPackageInstalls() }.getOrDefault(true)) {
            runCatching { com.ismartcoding.plain.agent.AccessRequests.request(appContext, "install_apps", "admin web app (install app)") }
        }
        val sources = mutableListOf<FileInputStream>()
        try {
            apks.forEach { sources += it.inputStream() }
            val installer = appContext.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val total = apks.sumOf { it.length() }
            if (total > 0) params.setSize(total)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                try {
                    sources.forEachIndexed { index, source ->
                        session.openWrite("apk_$index.apk", 0, source.channel.size()).use { out ->
                            source.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    val callback = Intent(appContext, PackageInstallReceiver::class.java)
                    val pending = PendingIntent.getBroadcast(
                        appContext, sessionId, callback,
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    session.commit(pending.intentSender)
                } catch (error: Exception) {
                    runCatching { session.abandon() }
                    throw error
                }
            }
        } finally {
            sources.forEach { source -> runCatching { source.close() } }
        }
    }
}
