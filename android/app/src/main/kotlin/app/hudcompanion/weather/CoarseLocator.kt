// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper

/**
 * The platform side of the weather place (WEATHER-PHONE): `ACCESS_COARSE_LOCATION` only (no fine, no background
 * location), the last known fix and the updates of the fused provider (network if the phone has none) while the app's
 * screen is on (the listener is removed by [stop] when it goes off, security review I-6), every [MIN_DISTANCE_M] at
 * most. Each fix is rounded to a [CoarsePoint] here, so the raw position never
 * leaves this class; Android itself hands an app with the coarse permission only a blurred place.
 */
internal class CoarseLocator(
    private val app: Context,
    private val onPoint: (CoarsePoint) -> Unit,
) {
    private val listener = LocationListener { deliver(it) }
    private var manager: LocationManager? = null
    private val updates =
        UpdatesLease(
            acquire = ::register,
            release = { runCatching { manager?.removeUpdates(listener) } },
        )

    /** True when the coarse location permission is granted now (a fresh fact each time, never stored). */
    fun granted(): Boolean =
        app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Starts the updates once (main thread) when the permission is granted; false when it is not. */
    fun start(): Boolean = granted() && updates.start()

    /** Removes the listener (security review I-6): the app is no location user while its screen is off. */
    fun stop() = updates.stop()

    @SuppressLint("MissingPermission") // checked by granted() right before; a revoke throws and is caught
    private fun register(): Boolean {
        val found = app.getSystemService(LocationManager::class.java)
        val provider =
            found?.let { m -> PROVIDERS.firstOrNull { runCatching { m.hasProvider(it) }.getOrDefault(false) } }
        if (found == null || provider == null) return false
        manager = found
        runCatching { found.getLastKnownLocation(provider)?.let(::deliver) }
        return runCatching {
            found.requestLocationUpdates(provider, 0L, MIN_DISTANCE_M, listener, Looper.getMainLooper())
        }.isSuccess
    }

    private fun deliver(fix: Location) {
        CoarsePoint.of(fix.latitude, fix.longitude)?.let(onPoint)
    }

    private companion object {
        /** The "about 1 km" of the Lead's order: the platform reports a new place only after such a move. */
        const val MIN_DISTANCE_M = 1_000f
        val PROVIDERS = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
    }
}
