package com.ismartcoding.plain.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * MindCore-Desk 4.0.14: "Locate" for the admin web app.
 * Uses Android's LocationManager only after the user granted Location through the normal
 * Grant-access request. Returns a fresh fix when possible (up to ~8 s), else the newest last-known fix.
 */
object DeviceLocation {
    private val executor = Executors.newSingleThreadExecutor()

    fun hasForeground(ctx: Context): Boolean =
        granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) || granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun hasBackground(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 || granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    suspend fun locate(ctx: Context): JsonObject {
        val app = ctx.applicationContext
        if (!hasForeground(app)) {
            val req = runCatching { AccessRequests.request(app, "location", "admin web app (Locate)") }.getOrNull()
            return buildJsonObject {
                put("ok", false)
                put("error", "location_permission_missing")
                put("message", "Location is not allowed on this phone yet. A Grant access request was sent: tap Allow on the phone, then press Locate again.")
                put("request_sent", req != null)
            }
        }
        val lm = app.getSystemService(LocationManager::class.java)
            ?: return buildJsonObject { put("ok", false); put("error", "no_location_service"); put("message", "This phone has no location service.") }
        val enabled = runCatching { lm.isLocationEnabled }.getOrDefault(true)
        if (!enabled) {
            return buildJsonObject {
                put("ok", false)
                put("error", "location_off")
                put("message", "Location is switched off in the phone's quick settings. Ask the user to turn Location on.")
            }
        }
        val fresh = withTimeoutOrNull(8_000L) { currentFix(app, lm) }
        val fix = fresh ?: lastKnown(app, lm)
        if (fix == null) {
            return buildJsonObject {
                put("ok", false)
                put("error", "no_fix")
                put("message", if (hasBackground(app)) "The phone has no location fix yet. Try again outdoors or in a minute."
                    else "No fix while MindCore-Desk is in the background. Grant 'Allow all the time' on the phone (a request was sent) or open the app, then try again.")
                put("background_granted", hasBackground(app))
            }.also {
                if (!hasBackground(app)) runCatching { AccessRequests.request(app, "background_location", "admin web app (Locate)") }
            }
        }
        return buildJsonObject {
            put("ok", true)
            put("latitude", fix.latitude)
            put("longitude", fix.longitude)
            put("accuracy_m", if (fix.hasAccuracy()) fix.accuracy.toDouble() else -1.0)
            if (fix.hasAltitude()) put("altitude_m", fix.altitude)
            if (fix.hasSpeed()) put("speed_mps", fix.speed.toDouble())
            if (fix.hasBearing()) put("bearing", fix.bearing.toDouble())
            put("provider", fix.provider ?: "")
            put("time_ms", fix.time)
            put("fresh", fresh != null)
            put("background_granted", hasBackground(app))
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentFix(ctx: Context, lm: LocationManager): Location? {
        val provider = when {
            granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) -> LocationManager.GPS_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
            else -> null
        } ?: return null
        return suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT >= 30) {
                val signal = CancellationSignal()
                cont.invokeOnCancellation { runCatching { signal.cancel() } }
                runCatching {
                    lm.getCurrentLocation(provider, signal, executor) { loc -> if (cont.isActive) cont.resume(loc) }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) { if (cont.isActive) cont.resume(location) }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                runCatching {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(ctx: Context, lm: LocationManager): Location? {
        val providers = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        return providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
    }
}
