package com.smarthommy.app.data

import com.smarthommy.app.data.model.PresenceReport
import com.smarthommy.app.data.model.PresenceStatus
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What arrive & leave needs from the phone; Android geofencing in the app, a fake in tests. */
interface PresencePlatform {
    /** This install's id on the server, made once. */
    val phoneId: String
    val deviceName: String
    /** Arrive & leave is turned on for this phone (kept across restarts). */
    var enabled: Boolean
    /** Precise location "while using the app". */
    fun hasLocation(): Boolean
    /** Location "all the time", so geofences work while the app is closed. */
    fun hasBackgroundLocation(): Boolean
    /** Watches a circle around home; the system reports entering and leaving it (and where the phone is now). */
    suspend fun watch(latitude: Double, longitude: Double, radiusMeters: Float)
    suspend fun stopWatching()
}

data class PresenceState(
    val loading: Boolean = true,
    val error: String? = null,
    val status: PresenceStatus? = null,
    val enabled: Boolean = false,
    val hasLocation: Boolean = false,
    val hasBackgroundLocation: Boolean = false,
    val phoneId: String = "",
) {
    /** This phone's last report, if it reports. */
    val thisPhone get() = status?.phones?.firstOrNull { it.id == phoneId }

    /** Turned on and allowed, so it works with the app closed. */
    val working get() = enabled && hasLocation && hasBackgroundLocation
}

class PresenceRepository(private val api: () -> ApiService, private val platform: PresencePlatform) {
    private val _state = MutableStateFlow(PresenceState(enabled = platform.enabled, phoneId = platform.phoneId))
    val state: StateFlow<PresenceState> = _state.asStateFlow()

    private fun permissions() = _state.update {
        it.copy(enabled = platform.enabled, hasLocation = platform.hasLocation(), hasBackgroundLocation = platform.hasBackgroundLocation())
    }

    /** Reads who's home and, if turned on, makes sure the geofence is in place (it's lost on reboot or app update). */
    suspend fun refresh(home: Pair<Double, Double>?) {
        permissions()
        load()
        if (_state.value.working && home != null) runCatching { platform.watch(home.first, home.second, RADIUS_METERS) }
    }

    /** Reads who's home. */
    suspend fun load() {
        _state.update { it.copy(loading = it.status == null, error = null) }
        try {
            val status = api().presence()
            _state.update { it.copy(loading = false, status = status) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    /**
     * Turns arrive & leave on for this phone. Returns a message if it can't (no home location,
     * no permission); the screen asks for the permission first.
     */
    suspend fun enable(home: Pair<Double, Double>?): Failure {
        permissions()
        if (home == null) return "Set your home's location first (Settings → Location)."
        if (!platform.hasLocation()) return "SmartHommy needs your location to notice when you get home."
        platform.enabled = true
        permissions()
        return try {
            platform.watch(home.first, home.second, RADIUS_METERS)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            platform.enabled = false
            permissions()
            "Couldn't start: ${e.message ?: "location services are off"}"
        }
    }

    /** Turns it off: stops watching and stops counting this phone at home or away. */
    suspend fun disable(): Failure {
        platform.enabled = false
        runCatching { platform.stopWatching() }
        permissions()
        return remove(platform.phoneId)
    }

    /** The system says the phone entered (home) or left the circle. Also used by the geofence receiver. */
    suspend fun report(home: Boolean): Failure = try {
        val status = api().reportPresence(platform.phoneId, PresenceReport(platform.deviceName, home))
        _state.update { it.copy(status = status) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.userMessage()
    }

    suspend fun remove(phoneId: String): Failure = try {
        val status = api().removePresencePhone(phoneId)
        _state.update { it.copy(status = status) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: retrofit2.HttpException) {
        // Already gone is fine.
        if (e.code() == 404) null else "Couldn't remove the phone: ${e.userMessage()}"
    } catch (e: Exception) {
        "Couldn't remove the phone: ${e.userMessage()}"
    }

    /** After a permission prompt or a visit to the system settings. */
    fun permissionsChanged() = permissions()

    fun clear() {
        _state.value = PresenceState(enabled = platform.enabled, phoneId = platform.phoneId)
    }

    companion object {
        /** Big enough for phone location to be reliable, small enough to mean "home" in a town. */
        const val RADIUS_METERS = 150f
    }
}
