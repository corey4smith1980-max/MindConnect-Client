package com.ismartcoding.plain.features.settings

/**
 * MindCore-Desk in-app updater. Queries the console manifest at
 * https://mindcore.network/downloads/latest.json instead of upstream PlainApp GitHub releases
 * (those builds are a different brand and signing key).
 */
object UpdatesClient {
    const val MANIFEST_URL = "https://mindcore.network/downloads/latest.json"

    suspend fun check(automatic: Boolean = false): String =
        MindCoreUpdatePlatform.check(automatic)
}
