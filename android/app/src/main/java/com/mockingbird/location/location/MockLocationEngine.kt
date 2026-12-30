package com.mockingbird.location.location

import android.content.Context
import androidx.core.content.edit
import android.app.AppOpsManager
import android.os.Build
import android.location.provider.ProviderProperties
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log
import com.mockingbird.location.data.GeoPoint

/**
 * Supplies mock GPS locations via Android's test provider API.
 * Requires Mockingbird selected as the mock location app in Developer options.
 */
class MockLocationEngine(context: Context) {

    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var providerReady = false
    private val ownership = context.getSharedPreferences("gps_session", Context.MODE_PRIVATE)
    val cleanupPending: Boolean get() = ownership.getBoolean("registered", false)

    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val packageName = context.packageName

    // Checking setup must never replace the real GPS provider.
    fun isMockAppSelected(): Boolean =
        ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, android.os.Process.myUid(), packageName) ==
            AppOpsManager.MODE_ALLOWED

    private fun ensureProvider() {
        if (providerReady) return
        if (Build.VERSION.SDK_INT >= 31) {
            val properties = ProviderProperties.Builder()
                .setHasAltitudeSupport(true)
                .setHasSpeedSupport(true)
                .setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(ProviderProperties.ACCURACY_FINE)
                .build()
            locationManager.addTestProvider(PROVIDER, properties)
        } else {
            addLegacyProvider()
        }
        ownership.edit { putBoolean("registered", true) }
        providerReady = true
        locationManager.setTestProviderEnabled(PROVIDER, true)
    }

    // Both constants inline to 1, matching Criteria.POWER_LOW and ACCURACY_FINE on API 26–30.
    // The legacy overload is annotated with the newer ProviderProperties IntDefs in SDK 37.
    @android.annotation.SuppressLint("InlinedApi")
    @Suppress("DEPRECATION")
    private fun addLegacyProvider() {
        locationManager.addTestProvider(
            PROVIDER, false, false, false, false, true, true, true,
            ProviderProperties.POWER_USAGE_LOW, ProviderProperties.ACCURACY_FINE
        )
    }

    fun push(point: GeoPoint) {
        ensureProvider()
        val location = Location(PROVIDER).apply {
            latitude = point.latitude
            longitude = point.longitude
            altitude = point.altitude
            accuracy = point.accuracy
            bearing = point.bearing
            speed = point.speedMps
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        locationManager.setTestProviderLocation(PROVIDER, location)
    }

    fun teardown() {
        if (!providerReady && !cleanupPending) return
        providerReady = false
        // Android forbids removal after revocation. Keep the ownership flag and retry on resume.
        if (!isMockAppSelected()) return
        try {
            locationManager.removeTestProvider(PROVIDER)
            ownership.edit { remove("registered") }
        } catch (_: IllegalArgumentException) {
            // The system may already have removed it on reboot.
            ownership.edit { remove("registered") }
        } catch (error: SecurityException) {
            Log.i(TAG, "Waiting for mock location access to clean up GPS.")
        }
    }

    companion object {
        private const val TAG = "MockLocationEngine"
        const val PROVIDER = LocationManager.GPS_PROVIDER
    }
}
