package com.mockingbird.location.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationCompat
import com.mockingbird.location.data.GeoPoint
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

class DeviceGps(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    data class Fix(val point: GeoPoint, val mock: Boolean, val elapsed: Long) {
        val ageMs get() = SystemClock.elapsedRealtime() - elapsed
    }

    /** Read without activating providers or requesting a network fix. */
    fun lastKnown(): List<ObservedFix> {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val providers = buildList {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (android.os.Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        return providers.mapNotNull { name ->
            try {
                if (!manager.isProviderEnabled(name)) return@mapNotNull null
                val fix = manager.getLastKnownLocation(name) ?: return@mapNotNull null
                if (!fix.hasAccuracy() || fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0)
                    return@mapNotNull null
                ObservedFix(GeoPoint(fix.latitude, fix.longitude, accuracy = fix.accuracy),
                    LocationCompat.isMock(fix), fix.elapsedRealtimeNanos / 1_000_000, name)
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    fun fixes() = callbackFlow {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Precise location required")
        }
        val gps = LocationManager.GPS_PROVIDER
        check(manager.isProviderEnabled(gps)) { "Turn on device GPS, then arm again." }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!location.hasAccuracy()) return
                trySend(Fix(
                    GeoPoint(location.latitude, location.longitude, accuracy = location.accuracy),
                    LocationCompat.isMock(location), location.elapsedRealtimeNanos / 1_000_000
                ))
            }
            override fun onProviderDisabled(provider: String) {
                close(IllegalStateException("GPS was turned off. Enable location before arming again."))
            }
            override fun onProviderEnabled(provider: String) = Unit
            @Deprecated("Not called on Android Q or newer")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        manager.requestLocationUpdates(gps, 1000L, 0f, listener, Looper.getMainLooper())
        awaitClose { manager.removeUpdates(listener) }
    }
}
