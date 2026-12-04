package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.HomeSummary
import com.smarthommy.app.data.model.IntegrationStatusBrief
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.applying
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

data class HomeState(
    val loading: Boolean = true,
    val error: String? = null,
    val rooms: List<Room> = emptyList(),
    val devices: List<Device> = emptyList(),
    val integrations: List<IntegrationStatusBrief> = emptyList(),
) {
    val summary: HomeSummary get() = summarize(devices)
    fun device(id: String): Device? = devices.firstOrNull { it.id == id }
}

/**
 * Single source of truth for the home's rooms and devices. Loaded over REST,
 * kept current by live WebSocket events, updated optimistically on commands.
 */
class HomeRepository(private val api: () -> ApiService) {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-off messages for a snackbar, e.g. a failed command. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    suspend fun refresh() {
        _state.update { it.copy(loading = it.devices.isEmpty(), error = null) }
        try {
            val home = api().home()
            _state.update {
                it.copy(loading = false, error = null, rooms = home.rooms, devices = sorted(home.devices), integrations = home.integrations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    suspend fun send(deviceId: String, command: Command) {
        val before = _state.value.device(deviceId) ?: return
        replace(before.applying(command))
        try {
            replace(api().command(deviceId, command.toJson()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            replace(before)
            _messages.tryEmit("${before.name}: ${e.userMessage()}")
        }
    }

    suspend fun rename(deviceId: String, name: String?) = patch(deviceId, buildJsonObject {
        if (name.isNullOrBlank()) put("name", JsonNull) else put("name", name.trim())
    })

    suspend fun moveToRoom(deviceId: String, roomId: String?) = patch(deviceId, buildJsonObject {
        if (roomId == null) put("roomId", JsonNull) else put("roomId", roomId)
    })

    suspend fun setFavourite(deviceId: String, favourite: Boolean) = patch(deviceId, buildJsonObject { put("favourite", favourite) })

    suspend fun createRoom(name: String): Room? = try {
        val room = api().createRoom(buildJsonObject {
            put("name", name.trim())
            put("sortOrder", _state.value.rooms.size)
        })
        _state.update { it.copy(rooms = it.rooms + room) }
        room
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _messages.tryEmit(e.userMessage())
        null
    }

    private suspend fun patch(deviceId: String, body: JsonObject) {
        try {
            replace(api().updateDevice(deviceId, body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.tryEmit(e.userMessage())
        }
    }

    /** Apply one live event from the server's WebSocket. */
    fun handleEvent(event: JsonObject) {
        when (event["type"]?.jsonPrimitive?.content) {
            "device.state", "device.added", "device.updated" -> {
                val device = event["device"]?.let { runCatching { AppJson.decodeFromJsonElement(Device.serializer(), it) }.getOrNull() }
                if (device != null) replace(device, addIfMissing = true)
            }
            "device.removed" -> {
                val id = event["deviceId"]?.jsonPrimitive?.content ?: return
                _state.update { s -> s.copy(devices = s.devices.filterNot { it.id == id }) }
            }
            "integration.status" -> {
                val id = event["integrationId"]?.jsonPrimitive?.content ?: return
                val status = event["status"]?.jsonPrimitive?.content ?: return
                val error = event["error"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
                _state.update { s ->
                    s.copy(integrations = s.integrations.map { if (it.id == id) it.copy(status = status, error = error) else it })
                }
            }
        }
    }

    fun clear() {
        _state.value = HomeState()
    }

    private fun replace(device: Device, addIfMissing: Boolean = false) {
        _state.update { s ->
            val exists = s.devices.any { it.id == device.id }
            when {
                exists -> s.copy(devices = s.devices.map { if (it.id == device.id) device else it })
                addIfMissing -> s.copy(devices = sorted(s.devices + device))
                else -> s
            }
        }
    }

    private fun sorted(devices: List<Device>) = devices.sortedBy { it.name.lowercase() }
}

/** Same aggregation as the server's GET /home summary, recomputed as live events arrive. */
fun summarize(devices: List<Device>): HomeSummary {
    val online = devices.filter { it.online }
    fun sensorValues(kind: String) = online.flatMap { d ->
        d.sensors.filter { it.state.kind == kind }.mapNotNull { it.state.number } +
            if (kind == "temperature") listOfNotNull(d.cap<Thermostat>()?.state?.ambient) else emptyList()
    }
    fun avg(xs: List<Double>) = if (xs.isEmpty()) null else (xs.average() * 10).roundToInt() / 10.0
    val power = sensorValues("power")
    return HomeSummary(
        temperature = avg(sensorValues("temperature")),
        humidity = avg(sensorValues("humidity")),
        powerWatts = if (power.isEmpty()) null else (power.sum() * 10).roundToInt() / 10.0,
        devicesOnline = online.size,
        devicesTotal = devices.size,
    )
}
