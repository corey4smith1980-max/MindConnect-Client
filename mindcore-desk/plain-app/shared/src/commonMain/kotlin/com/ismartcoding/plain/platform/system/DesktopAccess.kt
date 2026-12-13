package com.ismartcoding.plain.platform.system

import com.ismartcoding.plain.preferences.PrefKeys

import com.ismartcoding.plain.Prefs

/**
 * MindCore-Desk 4.0.13: remote access (the phone's LAN/web server API that the console web window uses) is
 * permanently ON. The home-page switch is hidden, and any caller that asks to turn it off (quick-settings tile,
 * broadcast command) keeps it enabled.
 */
@Suppress("UNUSED_PARAMETER")
suspend fun setRemoteAccessEnabled(enabled: Boolean): Boolean = Prefs.set(PrefKeys.REMOTE_ACCESS, true)

/** Turns remote access on if it is off (called at app start). */
suspend fun ensureRemoteAccessEnabled() {
    Prefs.set(PrefKeys.REMOTE_ACCESS, true)
}
