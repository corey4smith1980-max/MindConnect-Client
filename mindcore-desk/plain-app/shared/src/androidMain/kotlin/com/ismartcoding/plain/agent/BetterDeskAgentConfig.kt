package com.ismartcoding.plain.agent

import android.content.Context

/**
 * Server profiles the MindCore-Desk agent can use.
 *
 * PUBLIC: the permanent production bake (mindcore.network, IP fallback). Always available,
 *         cannot be edited on locked (end-user) builds.
 * LAN:    optional on-premises MindCore-Desk server reached over the local network. Uses the
 *         same ports/key layout; the baked PUBLIC values are kept untouched so switching back
 *         is one tap.
 */
enum class AgentServerProfile { PUBLIC, LAN }

/**
 * ID / Relay / API / CDAP server configuration for the MindCore-Desk Android agent.
 *
 * Production values are baked at build time through Gradle properties (see app/build.gradle.kts
 * and gradle.properties: BETTERDESK_*). Runtime state (selected profile + LAN host) is persisted
 * in SharedPreferences so it survives reboots and app updates.
 */
object BetterDeskAgentConfig {
    private const val PREFS_NAME = "mindcore_server_profile"
    private const val KEY_PROFILE = "profile"
    private const val KEY_LAN_HOST = "lan_host"
    private const val KEY_LAN_KEY = "lan_key"
    private const val FAILURES_BEFORE_HOST_SWITCH = 2

    // ---- Permanent production bake -------------------------------------------------------
    @Volatile var publicHost: String = "104.207.90.103"; private set
    @Volatile var publicFallbackHost: String = "mindcore.network"; private set

    @Volatile var idPort: Int = 21116; private set
    @Volatile var relayPort: Int = 21117; private set
    @Volatile var apiPort: Int = 21121; private set
    @Volatile var cdapPort: Int = 21122; private set

    /** Baked production API URL template; the host part is swapped to the IP fallback when needed. */
    @Volatile private var publicApiUrl: String = "http://104.207.90.103:21121"
    @Volatile private var publicCdapWsUrl: String = "wss://mindcore.network/cdap"

    @Volatile var publicServerKey: String = "ddU+/IrwdxX+Y/CGwJK7Ap3/lGNvYrLMTXcizekHlWo="; private set

    /** When true (end-user builds) the PUBLIC server settings are read-only in the UI. */
    @Volatile var serverLocked: Boolean = true; private set

    /** When false the LAN profile toggle is hidden entirely. */
    @Volatile var lanOptionEnabled: Boolean = true; private set

    @Volatile var appVersion: String = "4.0.0"; private set

    // ---- Runtime state ---------------------------------------------------------------------
    @Volatile var profile: AgentServerProfile = AgentServerProfile.PUBLIC; private set
    @Volatile var lanHost: String = ""; private set
    @Volatile private var lanServerKey: String = ""
    @Volatile var usingFallbackHost: Boolean = false; private set
    @Volatile private var failureStreak: Int = 0
    @Volatile private var loaded = false

    // ---- Effective endpoints (read by the agent) ---------------------------------------------
    private val activePublicHost: String
        get() = if (usingFallbackHost && publicFallbackHost.isNotBlank()) publicFallbackHost else publicHost

    private val isLan: Boolean
        get() = profile == AgentServerProfile.LAN && lanHost.isNotBlank()

    val idServer: String
        get() = if (isLan) lanHost else activePublicHost

    val relayServer: String
        get() = if (isLan) lanHost else activePublicHost

    val apiUrl: String
        get() = if (isLan) "http://${hostForUrl(lanHost)}:$apiPort" else swapHost(publicApiUrl, activePublicHost)

    val cdapWsUrl: String
        get() = when {
            isLan -> "ws://${hostForUrl(lanHost)}:$cdapPort/cdap"
            // TLS (wss://) must keep the certificate's hostname (mindcore.network); swapping it to
            // the bare IP would fail certificate validation.
            publicCdapWsUrl.startsWith("wss://", ignoreCase = true) -> publicCdapWsUrl
            else -> swapHost(publicCdapWsUrl, activePublicHost)
        }

    val serverPublicKey: String
        get() = if (isLan && lanServerKey.isNotBlank()) lanServerKey else publicServerKey

    /**
     * Enrollment fingerprint: stable per profile so a DNS -> IP fallback switch does not force a
     * re-enrollment, while switching PUBLIC <-> LAN (different servers) does.
     */
    val enrollmentFingerprint: String
        get() = if (isLan) "LAN|$lanHost|$serverPublicKey" else "PUBLIC|$publicHost|$publicServerKey"

    val profileLabel: String
        get() = if (isLan) "LAN" else if (usingFallbackHost) "Public (IP fallback)" else "Public"

    fun configure(
        idServer: String = publicHost,
        idPort: Int = this.idPort,
        relayServer: String = publicHost,
        relayPort: Int = this.relayPort,
        apiUrl: String = publicApiUrl,
        cdapWsUrl: String = publicCdapWsUrl,
        serverPublicKey: String = publicServerKey,
        appVersion: String = this.appVersion,
        fallbackHost: String = publicFallbackHost,
        serverLocked: Boolean = this.serverLocked,
        lanOptionEnabled: Boolean = this.lanOptionEnabled,
    ) {
        if (idServer.isNotBlank()) publicHost = idServer.trim()
        if (idPort > 0) this.idPort = idPort
        // Relay shares the ID host in every MindCore-Desk deployment; kept as a parameter for
        // source compatibility with older call sites.
        if (relayServer.isNotBlank() && idServer.isBlank()) publicHost = relayServer.trim()
        if (relayPort > 0) this.relayPort = relayPort
        if (apiUrl.isNotBlank()) {
            publicApiUrl = apiUrl.trim().trimEnd('/')
            portOf(publicApiUrl)?.let { apiPort = it }
        }
        if (cdapWsUrl.isNotBlank()) {
            publicCdapWsUrl = cdapWsUrl.trim()
            portOf(publicCdapWsUrl)?.let { cdapPort = it }
        }
        if (serverPublicKey.isNotBlank()) publicServerKey = serverPublicKey.trim()
        if (appVersion.isNotBlank()) this.appVersion = appVersion.trim()
        publicFallbackHost = fallbackHost.trim()
        this.serverLocked = serverLocked
        this.lanOptionEnabled = lanOptionEnabled
    }

    /** Load the persisted profile. Safe to call repeatedly. */
    fun load(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        lanHost = p.getString(KEY_LAN_HOST, "").orEmpty()
        lanServerKey = p.getString(KEY_LAN_KEY, "").orEmpty()
        profile = runCatching { AgentServerProfile.valueOf(p.getString(KEY_PROFILE, null) ?: "PUBLIC") }
            .getOrDefault(AgentServerProfile.PUBLIC)
        if (!lanOptionEnabled || lanHost.isBlank()) profile = AgentServerProfile.PUBLIC
        loaded = true
    }

    fun ensureLoaded(context: Context) {
        if (!loaded) load(context)
    }

    /** Switch to the permanent public (production) server. */
    fun usePublic(context: Context) {
        profile = AgentServerProfile.PUBLIC
        usingFallbackHost = false
        failureStreak = 0
        persist(context)
    }

    /**
     * Switch to a LAN server. [host] is an IP or hostname on the local network (no scheme/port).
     * [serverKey] is optional; blank keeps the baked production key (same key on a mirrored LAN box).
     * Returns false if the host is invalid or the LAN option is disabled for this build.
     */
    fun useLan(context: Context, host: String, serverKey: String = ""): Boolean {
        if (!lanOptionEnabled) return false
        val clean = host.trim()
            .removePrefix("http://").removePrefix("https://").removePrefix("ws://").removePrefix("wss://")
            .substringBefore('/')
            .let { h -> if (h.count { it == ':' } == 1) h.substringBefore(':') else h }
        if (clean.isBlank() || clean.any { it.isWhitespace() }) return false
        lanHost = clean
        lanServerKey = serverKey.trim()
        profile = AgentServerProfile.LAN
        failureStreak = 0
        persist(context)
        return true
    }

    /** Called by the agent after a failed enrollment/connection. Alternates DNS host <-> IP fallback. */
    fun noteConnectionFailure() {
        if (isLan || publicFallbackHost.isBlank() || publicFallbackHost == publicHost) return
        failureStreak++
        if (failureStreak >= FAILURES_BEFORE_HOST_SWITCH) {
            usingFallbackHost = !usingFallbackHost
            failureStreak = 0
        }
    }

    fun noteConnectionSuccess() {
        failureStreak = 0
    }

    private fun persist(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_PROFILE, profile.name)
            .putString(KEY_LAN_HOST, lanHost)
            .putString(KEY_LAN_KEY, lanServerKey)
            .apply()
    }

    private fun hostForUrl(host: String): String = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

    private fun portOf(url: String): Int? =
        Regex("^[a-zA-Z]+://[^/]*:(\\d+)").find(url)?.groupValues?.get(1)?.toIntOrNull()

    /** Replace the host part of a scheme://host[:port]/path URL. */
    private fun swapHost(url: String, host: String): String {
        val m = Regex("^([a-zA-Z]+://)([^/:\\[]+|\\[[^\\]]+\\])(.*)$").find(url) ?: return url
        return m.groupValues[1] + hostForUrl(host) + m.groupValues[3]
    }
}
