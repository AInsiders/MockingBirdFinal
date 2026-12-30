package com.mockingbird.location.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mockingbird.location.MockingbirdApp
import com.mockingbird.location.location.prioritize
import com.mockingbird.location.data.FixedSettings
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.JoystickSettings
import com.mockingbird.location.data.LocationPreset
import com.mockingbird.location.data.RandomSettings
import com.mockingbird.location.data.RunState
import com.mockingbird.location.data.RoutePreset
import com.mockingbird.location.data.RouteSettings
import com.mockingbird.location.data.playback
import com.mockingbird.location.data.SimulationMode
import com.mockingbird.location.data.TriggerZone
import com.mockingbird.location.service.JoystickOverlayService
import com.mockingbird.location.service.SimulationService
import java.util.UUID
import java.lang.ref.SoftReference
import com.mockingbird.location.routing.OfflineRoadGraph
import com.mockingbird.location.routing.StreetMap
import com.mockingbird.location.routing.StreetAtlas
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as MockingbirdApp).container

    val snapshot = container.simulation.snapshot
    val fixedSettings = container.preferences.fixedSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, FixedSettings(selected = false))
    val routeDraft = kotlinx.coroutines.flow.MutableStateFlow<RouteSettings?>(null)
    val routeSettings = container.preferences.routeSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, RouteSettings())
    val randomSettings = container.preferences.randomSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, RandomSettings(selected = false))
    val joystickSettings = container.preferences.joystickSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, JoystickSettings(selected = false))
    val presets = container.preferences.locationPresets
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val routePresets = container.preferences.routePresets
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val zones = container.preferences.triggerZones
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val resumed = MutableStateFlow(false)
    private val deviceGpsReady = MutableStateFlow(false)

    fun visible(show: Boolean) {
        resumed.value = show
        container.simulation.visible(show)
    }

    fun refreshMockStatus() {
        deviceGpsReady.value = container.deviceGps.isAvailable()
        container.simulation.refreshMockStatus()
    }

    fun resumeZoneMonitoring() {
        if (!resumed.value || !deviceGpsReady.value || !snapshot.value.mockProviderReady ||
            snapshot.value.runState != RunState.STOPPED
        ) return
        try {
            SimulationService.watchZones(getApplication())
        } catch (_: IllegalStateException) {
            // Android only permits a new location foreground service from a visible app.
        } catch (_: SecurityException) {
            // Permission can change between checking it and starting the service.
        }
    }

    suspend fun devicePoint(): GeoPoint? = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
        container.deviceGps.fixes().first { !it.mock && it.ageMs in 0L..10000L && it.point.accuracy in 0.01f..50f }.point
    }

    val zoneGpsChecks = container.preferences.zoneGpsChecks
    fun allowZoneGpsChecks(enabled: Boolean) = container.preferences.allowZoneGpsChecks(enabled)
    val offerGpsChecks get() = !container.preferences.hasChosenGpsChecks
    fun resumeCurrentZones() {
        container.simulation.resumeZones()
        if (snapshot.value.runState == RunState.STOPPED) resumeZoneMonitoring()
    }

    fun pause() = SimulationService.pause(getApplication())
    fun resume() = SimulationService.resume(getApplication())
    fun stop() = SimulationService.stop(getApplication())

    private data class ManualStart(val mode: SimulationMode, val zoneId: String, val save: suspend () -> Unit)
    private var pendingStart: ManualStart? = null
    private val overrideMode = MutableStateFlow<SimulationMode?>(null)
    val zoneOverrideMode = overrideMode.asStateFlow()

    fun cancelZoneOverride() {
        pendingStart = null
        overrideMode.value = null
    }

    fun confirmZoneOverride() {
        val pending = pendingStart ?: return
        cancelZoneOverride()
        configure(pending.mode, run = true, overrideZoneId = pending.zoneId, save = pending.save)
    }

    private var starting = false
    private fun configure(mode: SimulationMode, run: Boolean, overrideZoneId: String? = null, save: suspend () -> Unit) {
        if (run && starting) return
        if (run) starting = true
        viewModelScope.launch {
            try {
                val currentZoneId = container.simulation.activeZoneId
                if (run && currentZoneId != null && currentZoneId != overrideZoneId) {
                    pendingStart = ManualStart(mode, currentZoneId, save)
                    overrideMode.value = mode
                    return@launch
                }
                save()
                if (run) {
                    if (mode == SimulationMode.JOYSTICK) JoystickOverlayService.start(getApplication(), overrideZoneId)
                    else SimulationService.start(getApplication(), mode, overrideZoneId)
                }
            } catch (error: java.io.IOException) {
                android.widget.Toast.makeText(getApplication(), "Could not save settings. Check storage.", android.widget.Toast.LENGTH_LONG).show()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: SecurityException) {
                android.widget.Toast.makeText(getApplication(), "Check location permissions in app settings.",
                    android.widget.Toast.LENGTH_SHORT).show()
            } catch (error: IllegalStateException) {
                android.widget.Toast.makeText(getApplication(), "Return to the app to start simulation.",
                    android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                if (run) starting = false
            }
        }
    }

    fun updateFixed(settings: FixedSettings, run: Boolean = false) =
        configure(SimulationMode.FIXED, run) { container.preferences.saveFixedSettings(settings) }

    fun updateRoute(settings: RouteSettings, run: Boolean = false) =
        configure(SimulationMode.ROUTE, run) {
            container.preferences.saveRouteSettings(settings)
            routeDraft.value = settings
        }

    fun updateRandom(settings: RandomSettings, run: Boolean = true) =
        configure(SimulationMode.RANDOM, run) { container.preferences.saveRandomSettings(settings) }

    fun updateJoystick(settings: JoystickSettings) =
        configure(SimulationMode.JOYSTICK, true) { container.preferences.saveJoystickSettings(settings) }

    val atlas = StreetAtlas { name -> application.assets.open(name) }
    private val streetFile = File(application.noBackupFilesDir, "local-streets.osm")
    private val streetLock = Mutex()
    private val streetArea = MutableStateFlow<StreetMap?>(null)
    val streets = streetArea.asStateFlow()

    init {
        viewModelScope.launch {
            combine(resumed, deviceGpsReady, snapshot.map { it.mockProviderReady }.distinctUntilChanged(),
                container.simulation.zonesAvailable) { visible, gps, selected, enabled ->
                visible && gps && selected && enabled
            }.distinctUntilChanged().collect { ready ->
                if (ready) {
                    if (snapshot.value.runState == RunState.STOPPED) resumeZoneMonitoring()
                    else container.simulation.watchZonesIfIdle()
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            streetLock.withLock {
                if (streetFile.exists()) {
                    try { streetArea.value = StreetMap.read(streetFile) }
                    catch (error: Exception) { android.util.Log.w("StreetMap", "Cannot open this region", error) }
                }
            }
        }
    }

    suspend fun importStreets(uri: android.net.Uri): StreetMap = withContext(Dispatchers.IO) {
        streetLock.withLock {
            val temp = File.createTempFile("streets", ".part", streetFile.parentFile)
            try {
                val source = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?: error("Cannot open this file.")
                source.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(32768)
                        var total = 0
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            total += size
                            require(total <= StreetMap.MAX_BYTES) { "Choose a local street extract under 16 MB." }
                            output.write(buffer, 0, size)
                        }
                    }
                }
                val map = StreetMap.read(temp)
                check(temp.renameTo(streetFile)) { "Could not save the offline street area." }
                streetArea.value = map
                map
            } finally { temp.delete() }
        }
    }

    suspend fun removeStreets() = withContext(Dispatchers.IO) {
        streetLock.withLock {
            if (!streetFile.exists() || streetFile.delete()) streetArea.value = null
        }
    }

    private var roads = SoftReference<OfflineRoadGraph>(null)

    suspend fun offlineRoads(plan: RouteSettings) = withContext(Dispatchers.Default) {
        val area = streetArea.value
        if (area != null && plan.points.all(area::covers)) {
            return@withContext area.graphFor(plan.travel).follow(plan).copy(areaName = "Imported area")
        }
        atlas.contains(plan.points)?.let { region ->
            val bundled = atlas.load(region)
            return@withContext bundled.graphFor(plan.travel).follow(plan).copy(areaName = region.city)
        }
        require(plan.travel == com.mockingbird.location.data.TravelMode.DRIVE) {
            "These pins need a detailed street area. Choose a covered city, draw a path or use a GPX track."
        }
        val graph = roads.get() ?: withContext(Dispatchers.IO) {
            getApplication<Application>().assets.open("roads.mbz").use { OfflineRoadGraph.read(it) }
        }.also { roads = SoftReference(it) }
        graph.follow(plan)
    }


    private fun editLibrary(change: suspend () -> Unit) = viewModelScope.launch {
        try {
            change()
        } catch (_: java.io.IOException) {
            android.widget.Toast.makeText(getApplication(), "Could not update library. Check storage.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun savePreset(name: String, point: GeoPoint, onSaved: () -> Unit) = editLibrary {
        val item = LocationPreset(UUID.randomUUID().toString(), name, point)
        container.preferences.editLocations { it + item }
        onSaved()
    }

    fun saveArea(name: String, settings: RandomSettings, onSaved: () -> Unit) = editLibrary {
        val item = LocationPreset(UUID.randomUUID().toString(), name, settings.origin, settings)
        container.preferences.editLocations { it + item }
        onSaved()
    }

    fun deletePreset(id: String) = editLibrary {
        container.preferences.editLocations { items -> items.filterNot { it.id == id } }
    }

    fun saveRoutePreset(name: String, route: RouteSettings, onSaved: () -> Unit) = editLibrary {
        val item = RoutePreset(UUID.randomUUID().toString(), name, route.points, route.useOnlineRoadFollow,
            route.playback())
        container.preferences.editRoutes { it + item }
        onSaved()
    }

    fun deleteRoutePreset(id: String) = editLibrary {
        container.preferences.editRoutes { items -> items.filterNot { it.id == id } }
    }

    fun saveZone(zone: TriggerZone, onSaved: () -> Unit = {}) = editLibrary {
        container.preferences.editZones { items ->
            if (items.any { it.id == zone.id }) items.map { if (it.id == zone.id) zone else it }
            else items + zone
        }
        onSaved()
    }

    fun prioritizeZone(id: String) = editLibrary {
        container.preferences.editZones { it.prioritize(id) }
    }

    fun deleteZone(id: String) = editLibrary {
        container.preferences.editZones { items -> items.filterNot { it.id == id } }
    }

    suspend fun importArchive(uri: android.net.Uri) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        container.offlineMapManager.importArchive(getApplication(), uri)
    }

    fun listArchives() = container.offlineMapManager.listArchives(getApplication())

    fun deleteArchive(file: java.io.File) {
        container.offlineMapManager.deleteArchive(file)
    }
}
