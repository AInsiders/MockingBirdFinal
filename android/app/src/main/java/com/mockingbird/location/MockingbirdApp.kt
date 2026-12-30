package com.mockingbird.location

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.mockingbird.location.data.AppContainer
import com.mockingbird.location.map.OfflineMapManager

class MockingbirdApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        createNotificationChannels()
        OfflineMapManager.configure(this)
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SIMULATION,
                getString(R.string.notification_channel_simulation),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_OVERLAY,
                getString(R.string.notification_channel_overlay),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    companion object {
        const val CHANNEL_SIMULATION = "simulation"
        const val CHANNEL_OVERLAY = "overlay"
    }
}
