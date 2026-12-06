package com.ismartcoding.plain.rust.host

import com.ismartcoding.plain.features.sessions.RustWebLogin
import com.ismartcoding.plain.features.sessions.WebLoginClosedFacts
import com.ismartcoding.plain.features.sessions.WebLoginCompletedFacts
import com.ismartcoding.plain.features.sessions.WebLoginRequestFacts
import com.ismartcoding.plain.lib.JsonHelper
import com.ismartcoding.plain.platform.notifications.sendWebLoginNotification
import com.ismartcoding.plain.ui.app.MainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray

/**
 * MindCore-Desk: when a web login arrives from loopback (the console PlainWeb tunnel),
 * auto-complete it. Operator auth is already enforced by the MindCore-Desk console session;
 * the phone must not show password / approve prompts for that path.
 */
internal object SessionHost {
    private val methods = setOf("systemWebLoginRequested", "systemWebLoginClosed", "systemWebLoginCompleted", "systemWebLoginSnapshot")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun handles(method: String): Boolean = method in methods

    fun handle(method: String, params: JsonObject): HostResult {
        when (method) {
            "systemWebLoginRequested" -> {
                val facts = JsonHelper.jsonDecodeFromElement<WebLoginRequestFacts>(params)
                if (isConsoleTunnel(facts.clientIp)) {
                    scope.launch { runCatching { RustWebLogin.complete(facts.requestId) } }
                    MainViewModel.pendingLoginRequest.value = null
                } else {
                    MainViewModel.pendingLoginRequest.value = facts
                }
            }
            "systemWebLoginSnapshot" -> {
                val facts = params.getValue("requests").jsonArray.lastOrNull()?.let {
                    JsonHelper.jsonDecodeFromElement<WebLoginRequestFacts>(it)
                }
                if (facts != null && isConsoleTunnel(facts.clientIp)) {
                    scope.launch { runCatching { RustWebLogin.complete(facts.requestId) } }
                    MainViewModel.pendingLoginRequest.value = null
                } else {
                    MainViewModel.pendingLoginRequest.value = facts
                }
            }
            "systemWebLoginClosed" -> {
                val closed = JsonHelper.jsonDecodeFromElement<WebLoginClosedFacts>(params)
                if (MainViewModel.pendingLoginRequest.value?.requestId == closed.requestId) MainViewModel.pendingLoginRequest.value = null
            }
            "systemWebLoginCompleted" -> {
                val facts = JsonHelper.jsonDecodeFromElement<WebLoginCompletedFacts>(params)
                val request = facts.request
                // Skip noisy "client connected" for the console tunnel (loopback).
                if (!isConsoleTunnel(facts.clientIp)) {
                    sendWebLoginNotification(request.appName, request.osName, facts.clientIp)
                }
            }
            else -> error("Unsupported session host method")
        }
        return hostResult(true)
    }

    private fun isConsoleTunnel(clientIp: String): Boolean {
        val ip = clientIp.trim().lowercase()
        return ip == "127.0.0.1" || ip == "::1" || ip == "localhost" || ip.startsWith("127.")
    }
}
