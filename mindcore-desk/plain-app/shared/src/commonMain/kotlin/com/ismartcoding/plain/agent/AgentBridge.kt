package com.ismartcoding.plain.agent

import kotlinx.coroutines.flow.StateFlow

enum class AgentConnectionState {
    DISCONNECTED,
    ENROLLING,
    CONNECTING,
    ONLINE,
    ERROR,
}

data class AgentUiState(
    val supported: Boolean = false,
    val connectionState: AgentConnectionState = AgentConnectionState.DISCONNECTED,
    val statusMessage: String = "",
    val deviceId: String = "",
    val serverEndpoint: String = "mindcore.network",
    val accessibilityEnabled: Boolean = false,
    val projectionActive: Boolean = false,
    /** "PUBLIC" (permanent mindcore.network bake) or "LAN" (optional local server). */
    val serverProfile: String = "PUBLIC",
    val serverProfileLabel: String = "Public",
    val lanHost: String = "",
    /** Public server settings are read-only on end-user builds. */
    val serverLocked: Boolean = true,
    val lanOptionEnabled: Boolean = true,
    val idPort: Int = 21116,
    val relayPort: Int = 21117,
)

expect object AgentBridge {
    val state: StateFlow<AgentUiState>
    fun requestScreenCapture()
    fun openAccessibilitySettings()
    fun reconnect()
    fun refreshPermissions()
    fun usePublicServer()
    /** Returns false when [host] is rejected or the LAN option is disabled for this build. */
    fun useLanServer(host: String): Boolean
}
