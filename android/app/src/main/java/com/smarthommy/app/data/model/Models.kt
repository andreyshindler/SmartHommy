package com.smarthommy.app.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Mirrors the backend's canonical device model (backend/src/core/model.ts).
 * Capabilities are what the UI renders controls from, so a new device type
 * needs no new screen.
 */

val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable(with = CapabilitySerializer::class)
sealed interface Capability {
    val type: String
}

@Serializable
data class OnOff(val state: State, override val type: String = "OnOff") : Capability {
    @Serializable data class State(val on: Boolean)
}

@Serializable
data class Brightness(val state: State, override val type: String = "Brightness") : Capability {
    @Serializable data class State(val brightness: Int)
}

@Serializable
data class ColorTemperature(
    val state: State,
    val range: Range,
    override val type: String = "ColorTemperature",
) : Capability {
    @Serializable data class State(val kelvin: Int)
    @Serializable data class Range(val min: Int, val max: Int)
}

@Serializable
data class ColorRgb(val state: State, override val type: String = "ColorRgb") : Capability {
    @Serializable data class State(val hex: String)
}

@Serializable
data class Thermostat(
    val state: State,
    val range: Range,
    val modes: List<String>,
    override val type: String = "Thermostat",
) : Capability {
    @Serializable data class State(val mode: String, val target: Double, val ambient: Double? = null)
    @Serializable data class Range(val min: Double, val max: Double, val step: Double)
}

@Serializable
data class OpenClose(val state: State, override val type: String = "OpenClose") : Capability {
    @Serializable data class State(val percent: Int)
}

@Serializable
data class Lock(val state: State, override val type: String = "Lock") : Capability {
    @Serializable data class State(val locked: Boolean)
}

@Serializable
data class Sensor(val state: State, override val type: String = "Sensor") : Capability {
    @Serializable
    data class State(val kind: String, val value: JsonPrimitive, val unit: String? = null) {
        val number: Double? get() = value.doubleOrNull
        val flag: Boolean? get() = value.booleanOrNull
    }
}

/** Speaker volume, 0–100. */
@Serializable
data class Volume(val state: State, override val type: String = "Volume") : Capability {
    @Serializable data class State(val level: Int, val muted: Boolean = false)
}

/** What a speaker is doing; app, title and artist only while something is loaded. */
@Serializable
data class Media(val state: State, override val type: String = "Media") : Capability {
    /** status: "playing" | "paused" | "buffering" | "idle". */
    @Serializable
    data class State(val status: String, val app: String? = null, val title: String? = null, val artist: String? = null)
}

/** A capability this app version doesn't know yet; kept so the device still loads. */
@Serializable(with = UnknownCapabilitySerializer::class)
data class UnknownCapability(override val type: String, val raw: JsonObject = JsonObject(emptyMap())) : Capability

object CapabilitySerializer : JsonContentPolymorphicSerializer<Capability>(Capability::class) {
    override fun selectDeserializer(element: JsonElement): KSerializer<out Capability> =
        when (element.jsonObject["type"]?.jsonPrimitive?.content) {
            "OnOff" -> OnOff.serializer()
            "Brightness" -> Brightness.serializer()
            "ColorTemperature" -> ColorTemperature.serializer()
            "ColorRgb" -> ColorRgb.serializer()
            "Thermostat" -> Thermostat.serializer()
            "OpenClose" -> OpenClose.serializer()
            "Lock" -> Lock.serializer()
            "Sensor" -> Sensor.serializer()
            "Volume" -> Volume.serializer()
            "Media" -> Media.serializer()
            else -> UnknownCapabilitySerializer
        }
}

/** Reads any object into UnknownCapability, keeping its fields, and writes those fields back as they were (for the offline cache). */
object UnknownCapabilitySerializer : KSerializer<UnknownCapability> {
    override val descriptor = JsonObject.serializer().descriptor

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): UnknownCapability {
        val obj = (decoder as kotlinx.serialization.json.JsonDecoder).decodeJsonElement().jsonObject
        return UnknownCapability(obj["type"]?.jsonPrimitive?.content ?: "?", obj)
    }

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: UnknownCapability) =
        encoder.encodeSerializableValue(JsonObject.serializer(), JsonObject(value.raw + ("type" to JsonPrimitive(value.type))))
}

@Serializable
data class Device(
    val id: String,
    val integrationId: String,
    val externalId: String,
    val name: String,
    val roomId: String? = null,
    val kind: String,
    val capabilities: List<Capability>,
    val online: Boolean,
    val favourite: Boolean = false,
    val updatedAt: String = "",
) {
    inline fun <reified T : Capability> cap(): T? = capabilities.filterIsInstance<T>().firstOrNull()
    val sensors: List<Sensor> get() = capabilities.filterIsInstance<Sensor>()
    /** Can speak announcements (a Google Cast speaker, for now). */
    val isSpeaker: Boolean get() = cap<Media>() != null
}

@Serializable
data class Room(val id: String, val name: String, val icon: String? = null, val sortOrder: Int = 0)

@Serializable
data class HomeSummary(
    val temperature: Double? = null,
    val humidity: Double? = null,
    val powerWatts: Double? = null,
    val devicesOnline: Int = 0,
    val devicesTotal: Int = 0,
)

@Serializable
data class IntegrationStatusBrief(val id: String, val displayName: String, val status: String, val error: String? = null)

@Serializable
data class HomeResponse(
    val summary: HomeSummary,
    val rooms: List<Room>,
    val devices: List<Device>,
    val integrations: List<IntegrationStatusBrief> = emptyList(),
)

@Serializable
data class IntegrationHealth(val ok: Boolean, val message: String? = null, val details: JsonObject? = null) {
    /** Tuya: "connected" | "connecting" | "disconnected" | "disabled". */
    val realtime: String? get() = details?.get("realtime")?.jsonPrimitive?.content
    val realtimeError: String? get() = details?.get("realtimeError")?.jsonPrimitive?.content
    /** Google Cast: whether the home bridge is connected (null for other integrations). */
    val bridgeConnected: Boolean? get() = details?.get("bridgeConnected")?.jsonPrimitive?.booleanOrNull
}

@Serializable
data class IntegrationInfo(
    val id: String,
    val displayName: String,
    val status: String,
    val error: String? = null,
    val deviceCount: Int = 0,
    val lastSyncAt: String? = null,
    val health: IntegrationHealth? = null,
    val config: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class AvailableIntegration(
    val id: String,
    val displayName: String,
    val description: String = "",
    val configSchema: JsonObject,
)

/** POST /devices/announce: speak [message] on the speakers, at [volume] just for the announcement. */
@Serializable data class AnnounceRequest(val deviceIds: List<String>, val message: String, val volume: Int? = null)

@Serializable data class DevicesResponse(val devices: List<Device>)
@Serializable data class RoomsResponse(val rooms: List<Room>)
@Serializable data class IntegrationsResponse(val integrations: List<IntegrationInfo>)
@Serializable data class AvailableIntegrationsResponse(val integrations: List<AvailableIntegration>)
@Serializable data class TokenResponse(val accessToken: String, val refreshToken: String)
@Serializable data class ApiError(val error: String = "", val message: String = "")
