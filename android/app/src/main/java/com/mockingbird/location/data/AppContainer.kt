package com.mockingbird.location.data

import android.content.Context
import com.mockingbird.location.location.MockLocationEngine
import com.mockingbird.location.location.SimulationController
import com.mockingbird.location.map.OfflineMapManager

class AppContainer(context: Context) {
    val appContext = context.applicationContext
    val preferences = PreferencesRepository(appContext)
    val mockEngine = MockLocationEngine(appContext)
    val offlineMapManager = OfflineMapManager
    val deviceGps = com.mockingbird.location.location.DeviceGps(appContext)
    val simulation = SimulationController(
        mockEngine = mockEngine,
        deviceGps = deviceGps,
        preferences = preferences
    )
}
