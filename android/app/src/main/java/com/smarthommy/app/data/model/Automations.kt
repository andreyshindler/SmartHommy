package com.smarthommy.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Scenes and automations, mirroring backend/src/core/automation.ts.
 * Sealed types use the JSON "type" field as their discriminator.
 */

/** A device command as stored in scenes and automations: `{ capability, params }`. */
@Serializable
data class DeviceCommand(val capability: String, val params: JsonObject) {
    fun int(key: String): Int? = (params[key] as? JsonPrimitive)?.intOrNull
    fun double(key: String): Double? = (params[key] as? JsonPrimitive)?.doubleOrNull
    fun bool(key: String): Boolean? = (params[key] as? JsonPrimitive)?.booleanOrNull
    fun string(key: String): String? = (params[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

fun Command.toDeviceCommand() = DeviceCommand(capability, toJson()["params"] as JsonObject)

@Serializable
data class SceneAction(val deviceId: String, val command: DeviceCommand)

@Serializable
data class Scene(
    val id: String,
    val name: String,
    val icon: String? = null,
    val actions: List<SceneAction>,
    val sortOrder: Int = 0,
)

/** What a scene looks like before it is saved. */
@Serializable
data class SceneInput(val name: String, val icon: String? = null, val actions: List<SceneAction>)

@Serializable
data class SceneRunResult(val sceneId: String, val ok: Boolean, val results: List<ActionResult>) {
    @Serializable data class ActionResult(val deviceId: String, val ok: Boolean, val error: String? = null)
}

/** Week days as the backend counts them: 0 = Sunday … 6 = Saturday. Empty means every day. */
typealias Days = List<Int>

@Serializable
sealed interface Trigger {
    @Serializable @SerialName("time")
    data class Time(val at: String, val days: Days? = null) : Trigger

    @Serializable @SerialName("sun")
    data class Sun(val event: String, val offsetMinutes: Int = 0, val days: Days? = null) : Trigger

    @Serializable @SerialName("device")
    data class DeviceState(
        override val deviceId: String,
        override val attribute: String,
        override val op: String,
        override val value: JsonPrimitive,
        val forMinutes: Int = 0,
    ) : Trigger, StateMatch

    /** "arrive": the first person gets home; "leave": the last one goes. */
    @Serializable @SerialName("presence")
    data class Presence(val event: String) : Trigger
}

/** "Device X's attribute <op> value", shared by device triggers and state conditions. */
interface StateMatch {
    val deviceId: String
    val attribute: String
    val op: String
    val value: JsonPrimitive
}

@Serializable
sealed interface Condition {
    @Serializable @SerialName("state")
    data class State(
        override val deviceId: String,
        override val attribute: String,
        override val op: String,
        override val value: JsonPrimitive,
    ) : Condition, StateMatch

    /** Between two times; wraps past midnight when after > before. */
    @Serializable @SerialName("time")
    data class TimeWindow(val after: String, val before: String) : Condition

    @Serializable @SerialName("days")
    data class OnDays(val days: Days) : Condition

    @Serializable @SerialName("sun")
    data class Sun(@SerialName("is") val state: String) : Condition

    /** "home": someone is home; "away": nobody is. */
    @Serializable @SerialName("presence")
    data class Presence(@SerialName("is") val state: String) : Condition
}

@Serializable
sealed interface Action {
    @Serializable @SerialName("device")
    data class Device(val deviceId: String, val command: DeviceCommand) : Action

    @Serializable @SerialName("scene")
    data class RunScene(val sceneId: String) : Action

    @Serializable @SerialName("delay")
    data class Delay(val seconds: Int) : Action

    /** A push notification to every phone; a blank title means the automation's name. */
    @Serializable @SerialName("notify")
    data class Notify(val message: String, val title: String? = null) : Action

    /** Speaks [message] on speakers; [volume] (0–100) only for the announcement, then it's put back. */
    @Serializable @SerialName("announce")
    data class Announce(val deviceIds: List<String>, val message: String, val volume: Int? = null) : Action
}

@Serializable
data class Automation(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val trigger: Trigger,
    val conditions: List<Condition> = emptyList(),
    val actions: List<Action>,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val lastError: String? = null,
    val nextRunAt: String? = null,
    /** Why it can't run as configured, in plain words (from the server). */
    val problems: List<String> = emptyList(),
)

@Serializable
data class AutomationInput(
    val name: String,
    val enabled: Boolean = true,
    val trigger: Trigger,
    val conditions: List<Condition>,
    val actions: List<Action>,
)

@Serializable
data class AutomationRun(
    val id: String,
    val at: String,
    val source: String,
    val ok: Boolean,
    val error: String? = null,
    val steps: List<Step> = emptyList(),
) {
    @Serializable data class Step(val action: String, val ok: Boolean, val error: String? = null)
}

@Serializable
data class HomeSettings(val timeZone: String, val latitude: Double? = null, val longitude: Double? = null) {
    val hasLocation: Boolean get() = latitude != null && longitude != null
}

@Serializable data class ScenesResponse(val scenes: List<Scene>)
@Serializable data class AutomationsResponse(val automations: List<Automation>)
@Serializable data class AutomationRunsResponse(val runs: List<AutomationRun>)

