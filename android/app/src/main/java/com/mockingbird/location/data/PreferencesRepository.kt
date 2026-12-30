package com.mockingbird.location.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.datastore.preferences.core.emptyPreferences

private val Context.dataStore by preferencesDataStore("mockingbird_prefs")

class PreferencesRepository(private val context: Context) {

    private val gson = Gson()

    // Device-only consent and opaque IDs. Excluded from cloud backup and device
    // transfer with the provider ownership flag. Never persist device coordinates.
    private val session = context.getSharedPreferences("gps_session", Context.MODE_PRIVATE)
    private val checks = MutableStateFlow(session.getBoolean("zone_gps_checks", false))
    val zoneGpsChecks = checks.asStateFlow()
    val hasChosenGpsChecks get() = session.contains("zone_gps_checks")
    fun allowZoneGpsChecks(allowed: Boolean) {
        session.edit { putBoolean("zone_gps_checks", allowed) }
        checks.value = allowed
    }

    var skippedVisits: Set<String>
        get() = session.getStringSet("skipped_visits", emptySet()).orEmpty().toSet()
        set(ids) {
            if (ids != skippedVisits) session.edit { putStringSet("skipped_visits", ids.toSet()) }
        }

    private val keyPresets = stringPreferencesKey("location_presets")
    private val keyRoutes = stringPreferencesKey("route_presets")
    private val keyZones = stringPreferencesKey("trigger_zones")
    private val keyFixed = stringPreferencesKey("fixed_settings")
    private val keyRoute = stringPreferencesKey("route_settings")
    private val keyRandom = stringPreferencesKey("random_settings")
    private val keyJoystick = stringPreferencesKey("joystick_settings")
    private val data = context.dataStore.data.catch { error ->
        if (error is java.io.IOException) emit(emptyPreferences()) else throw error
    }

    val locationPresets = data.map { it[keyPresets] }.distinctUntilChanged()
        .map { decodeList<LocationPreset>(it) }.flowOn(Dispatchers.Default)

    val routePresets = data.map { it[keyRoutes] }.distinctUntilChanged()
        .map { decodeList<RoutePreset>(it) }.flowOn(Dispatchers.Default)

    val triggerZones = data.map { it[keyZones] }.distinctUntilChanged()
        .map { decodeList<TriggerZone>(it) }.flowOn(Dispatchers.Default)

    val fixedSettings = data.map { it[keyFixed] }.distinctUntilChanged()
        .map { decode<FixedSettings>(it) ?: FixedSettings(selected = false) }.flowOn(Dispatchers.Default)

    val routeSettings = data.map { it[keyRoute] }.distinctUntilChanged()
        .map { decode<RouteSettings>(it) ?: RouteSettings() }.flowOn(Dispatchers.Default)

    val randomSettings = data.map { it[keyRandom] }.distinctUntilChanged()
        .map { decode<RandomSettings>(it) ?: RandomSettings(selected = false) }.flowOn(Dispatchers.Default)

    val joystickSettings = data.map { it[keyJoystick] }.distinctUntilChanged()
        .map { decode<JoystickSettings>(it) ?: JoystickSettings(selected = false) }.flowOn(Dispatchers.Default)

    suspend fun editLocations(change: (List<LocationPreset>) -> List<LocationPreset>) = withContext(Dispatchers.Default) {
        context.dataStore.edit { it[keyPresets] = gson.toJson(change(decodeList(it[keyPresets]))) }
    }

    suspend fun editRoutes(change: (List<RoutePreset>) -> List<RoutePreset>) = withContext(Dispatchers.Default) {
        context.dataStore.edit { it[keyRoutes] = gson.toJson(change(decodeList(it[keyRoutes]))) }
    }

    suspend fun editZones(change: (List<TriggerZone>) -> List<TriggerZone>) = withContext(Dispatchers.Default) {
        context.dataStore.edit { it[keyZones] = gson.toJson(change(decodeList(it[keyZones]))) }
    }

    suspend fun saveFixedSettings(value: FixedSettings) =
        context.dataStore.edit { it[keyFixed] = gson.toJson(value.copy(selected = true)) }

    suspend fun saveRouteSettings(value: RouteSettings) = withContext(Dispatchers.Default) {
        context.dataStore.edit { it[keyRoute] = gson.toJson(value) }
    }

    suspend fun saveRandomSettings(value: RandomSettings) =
        context.dataStore.edit { it[keyRandom] = gson.toJson(value) }

    suspend fun saveJoystickSettings(value: JoystickSettings) =
        context.dataStore.edit { it[keyJoystick] = gson.toJson(value) }

    private inline fun <reified T> decode(json: String?): T? =
        try { gson.fromJson(json, T::class.java) } catch (_: com.google.gson.JsonParseException) { null }

    private inline fun <reified T> decodeList(json: String?): List<T> {
        if (json.isNullOrBlank()) return emptyList()
        val type = object : TypeToken<List<T>>() {}.type
        return try {
            gson.fromJson<List<T?>>(json, type)?.filterNotNull().orEmpty()
        } catch (_: com.google.gson.JsonParseException) {
            emptyList()
        }
    }
}
