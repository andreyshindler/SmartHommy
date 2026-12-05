package com.smarthommy.app.data

import com.smarthommy.app.data.model.AnnounceRequest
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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
    /** Showing the copy saved on the phone; the server hasn't answered yet (or can't be reached). */
    val fromCache: Boolean = false,
    /** Epoch milliseconds the server last confirmed what's shown, or null before the first load. */
    val asOf: Long? = null,
) {
    /** The server can't be reached but there's a saved or earlier home to show. */
    val offline: Boolean get() = error != null && devices.isNotEmpty()
    val summary: HomeSummary get() = summarize(devices)
    fun device(id: String): Device? = devices.firstOrNull { it.id == id }
}

/**
 * Single source of truth for the home's rooms and devices. Loaded over REST,
 * kept current by live WebSocket events, updated optimistically on commands.
 */
class HomeRepository(
    private val api: () -> ApiService,
    private val cache: HomeCache = NoHomeCache,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-off messages for a snackbar, e.g. a failed command. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    suspend fun refresh() {
        if (_state.value.devices.isEmpty()) showCached()
        _state.update { it.copy(loading = it.devices.isEmpty(), error = null) }
        try {
            val home = api().home()
            val now = clock()
            _state.update {
                it.copy(
                    loading = false, error = null, rooms = home.rooms, devices = sorted(home.devices), integrations = home.integrations,
                    fromCache = false, asOf = now,
                )
            }
            runCatching { cache.write(HomeSnapshot(now, home.rooms, home.devices, home.integrations)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    /** Before the server answers: the home as it was last time, if the phone has it. */
    private suspend fun showCached() {
        val saved = runCatching { cache.read() }.getOrNull() ?: return
        _state.update {
            if (it.devices.isNotEmpty()) {
                it
            } else {
                it.copy(
                    loading = false, rooms = saved.rooms, devices = sorted(saved.devices), integrations = saved.integrations,
                    fromCache = true, asOf = saved.savedAt,
                )
            }
        }
    }

    /**
     * Saves what's shown now, with live updates applied, e.g. when the app goes to the background.
     * Only while connected: a stale or failed home isn't saved over a good one.
     */
    suspend fun save(live: Boolean) {
        val s = _state.value
        if (!live || s.fromCache || s.error != null || s.devices.isEmpty()) return
        runCatching { cache.write(HomeSnapshot(clock(), s.rooms, s.devices, s.integrations)) }
    }

    /** Applies the command at once, then the server's answer; on failure puts it back and returns (and posts) the message. */
    suspend fun send(deviceId: String, command: Command): Failure {
        val before = _state.value.device(deviceId) ?: return "That device is gone"
        replace(before.applying(command))
        return try {
            replace(api().command(deviceId, command.toJson()))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            replace(before)
            "${before.name}: ${e.userMessage()}".also { _messages.tryEmit(it) }
        }
    }

    /** Speaks [message] on the speakers; returns why it didn't work, if it didn't. */
    suspend fun announce(deviceIds: List<String>, message: String, volume: Int? = null): Failure = try {
        val response = api().announce(AnnounceRequest(deviceIds, message.trim(), volume))
        if (!response.isSuccessful) throw retrofit2.HttpException(response)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.userMessage()
    }

    suspend fun rename(deviceId: String, name: String?) = patch(deviceId, buildJsonObject {
        if (name.isNullOrBlank()) put("name", JsonNull) else put("name", name.trim())
    })

    suspend fun moveToRoom(deviceId: String, roomId: String?) = patch(deviceId, buildJsonObject {
        if (roomId == null) put("roomId", JsonNull) else put("roomId", roomId)
    })

    suspend fun setFavourite(deviceId: String, favourite: Boolean) = patch(deviceId, buildJsonObject { put("favourite", favourite) })

    suspend fun createRoom(name: String): Room? = try {
        // The server puts new rooms last.
        val room = api().createRoom(buildJsonObject { put("name", name.trim()) })
        _state.update { it.copy(rooms = it.rooms + room) }
        room
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _messages.tryEmit(e.userMessage())
        null
    }

    /**
     * Creates or updates a room and makes [deviceIds] exactly the devices in it:
     * devices ticked move in (from wherever they were), devices unticked move out.
     */
    suspend fun saveRoom(id: String?, name: String, icon: String?, deviceIds: Set<String>): Failure = try {
        val body = buildJsonObject {
            put("name", name.trim())
            if (icon == null) put("icon", JsonNull) else put("icon", icon)
        }
        val room = if (id == null) api().createRoom(body) else api().updateRoom(id, body)
        _state.update { s ->
            s.copy(rooms = if (s.rooms.any { it.id == room.id }) s.rooms.map { if (it.id == room.id) room else it } else s.rooms + room)
        }
        var failed = 0
        for (device in _state.value.devices) {
            val target = when {
                device.id in deviceIds && device.roomId != room.id -> room.id
                device.id !in deviceIds && device.roomId == room.id -> null
                else -> continue
            }
            try {
                replace(api().updateDevice(device.id, buildJsonObject { if (target == null) put("roomId", JsonNull) else put("roomId", target) }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
            }
        }
        if (failed == 0) null else "Saved, but $failed ${if (failed == 1) "device" else "devices"} didn't move. Try again."
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.userMessage()
    }

    /** Deletes a room; its devices stay, without a room. */
    suspend fun deleteRoom(id: String): Failure = try {
        val response = api().deleteRoom(id)
        if (!response.isSuccessful) throw retrofit2.HttpException(response)
        _state.update { s -> s.withRooms(s.rooms.filterNot { it.id == id }) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Couldn't delete the room: ${e.userMessage()}"
    }

    /** Moves a room one place up (-1) or down (+1); shown at once, put back if the server refuses. */
    suspend fun moveRoom(id: String, by: Int): Failure {
        val before = _state.value.rooms
        val from = before.indexOfFirst { it.id == id }
        val to = from + by
        if (from < 0 || to !in before.indices) return null
        val reordered = before.toMutableList().apply { add(to, removeAt(from)) }
            .mapIndexed { i, r -> r.copy(sortOrder = i) }
        _state.update { it.copy(rooms = reordered) }
        return try {
            val saved = api().reorderRooms(buildJsonObject { put("ids", JsonArray(reordered.map { JsonPrimitive(it.id) })) }).rooms
            _state.update { it.withRooms(saved) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(rooms = before) }
            "Couldn't move the room: ${e.userMessage()}"
        }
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
            "rooms.changed" -> {
                val rooms = event["rooms"]?.let { runCatching { AppJson.decodeFromJsonElement(RoomsListSerializer, it) }.getOrNull() } ?: return
                _state.update { it.withRooms(rooms) }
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

    /** Signed out: forget the home, on the phone too. */
    suspend fun clear() {
        _state.value = HomeState()
        runCatching { cache.clear() }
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

private val RoomsListSerializer = ListSerializer(Room.serializer())

/** New room list; devices whose room is gone are left without one, as the server does. */
private fun HomeState.withRooms(rooms: List<Room>): HomeState {
    val ids = rooms.map { it.id }.toSet()
    return copy(rooms = rooms, devices = devices.map { if (it.roomId != null && it.roomId !in ids) it.copy(roomId = null) else it })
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
