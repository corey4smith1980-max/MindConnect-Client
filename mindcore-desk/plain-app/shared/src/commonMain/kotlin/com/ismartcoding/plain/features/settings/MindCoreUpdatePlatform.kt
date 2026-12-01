package com.ismartcoding.plain.features.settings

internal expect object MindCoreUpdatePlatform {
    suspend fun check(automatic: Boolean): String
    fun startDownload()
    fun cancelDownload()
}
