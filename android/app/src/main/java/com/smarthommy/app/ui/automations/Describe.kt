package com.smarthommy.app.ui.automations

import com.smarthommy.app.data.model.Action
import com.smarthommy.app.data.model.Automation
import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.ColorTemperature
import com.smarthommy.app.data.model.Condition
import com.smarthommy.app.data.model.Days
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.DeviceCommand
import com.smarthommy.app.data.model.Lock
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.model.OpenClose
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.data.model.StateMatch
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.Trigger
import com.smarthommy.app.ui.device.ColorChoices
import com.smarthommy.app.ui.pretty
import com.smarthommy.app.ui.sensorLabel
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Plain-English text for scenes and automations ("At 07:00 on weekdays",
 * "Turn on Lamp"). Pure functions, so they are unit-tested.
 */

/** Week days in display order (Monday first), with the backend's numbers (0 = Sunday). */
val WeekDays = listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 0 to "Sun")

fun describeDays(days: Days?): String {
    val set = days.orEmpty().toSet()
    return when {
        set.isEmpty() || set.size == 7 -> "every day"
        set == setOf(1, 2, 3, 4, 5) -> "on weekdays"
        set == setOf(0, 6) -> "at weekends"
        else -> "on " + WeekDays.filter { it.first in set }.joinToString(", ") { it.second }
    }
}

fun describeOffset(minutes: Int): String {
    val m = kotlin.math.abs(minutes)
    return when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }
}

fun describeTrigger(t: Trigger, devices: List<Device>): String = when (t) {
    is Trigger.Time -> "At ${t.at} ${describeDays(t.days)}"
    is Trigger.Sun -> {
        val at = when {
            t.offsetMinutes == 0 -> "At ${t.event}"
            t.offsetMinutes < 0 -> "${describeOffset(t.offsetMinutes)} before ${t.event}"
            else -> "${describeOffset(t.offsetMinutes)} after ${t.event}"
        }
        "$at ${describeDays(t.days)}"
    }
    is Trigger.DeviceState -> {
        val text = describeMatch(t, devices, asEvent = true)
        if (t.forMinutes > 0) "$text for ${describeOffset(t.forMinutes)}" else text
    }
    is Trigger.Presence -> if (t.event == "arrive") "When the first person gets home" else "When the last person leaves"
}

fun describeCondition(c: Condition, devices: List<Device>): String = when (c) {
    is Condition.State -> describeMatch(c, devices, asEvent = false)
    is Condition.TimeWindow -> "Between ${c.after} and ${c.before}"
    is Condition.OnDays -> describeDays(c.days).replaceFirstChar { it.uppercase() }
    is Condition.Sun -> if (c.state == "up") "While the sun is up" else "While it's dark"
    is Condition.Presence -> if (c.state == "home") "While someone's home" else "While nobody's home"
}

/** The WHEN line of an automation card: its trigger, then its conditions. */
fun describeWhen(a: Automation, devices: List<Device>): String =
    (listOf(describeTrigger(a.trigger, devices)) + a.conditions.map { c ->
        // Device names keep their capitals; the fixed phrases continue the sentence.
        if (c is Condition.State) describeCondition(c, devices) else describeCondition(c, devices).replaceFirstChar { it.lowercase() }
    }).joinToString(", ")

fun describeAction(a: Action, devices: List<Device>, scenes: List<Scene>): String = when (a) {
    is Action.Device -> describeCommand(a.command, deviceName(a.deviceId, devices))
    is Action.RunScene -> "Run ${scenes.firstOrNull { it.id == a.sceneId }?.name ?: "a deleted scene"}"
    is Action.Delay -> "Wait ${describeDuration(a.seconds)}"
    is Action.Notify -> "Notify: “${a.message.ifBlank { "…" }}”"
    is Action.Announce -> "Say “${a.message.ifBlank { "…" }}” on ${speakerNames(a.deviceIds, devices)}"
}

/** "Kitchen speaker", "Kitchen and Bedroom", "3 speakers". */
fun speakerNames(ids: List<String>, devices: List<Device>): String = when (ids.size) {
    0 -> "no speakers"
    1 -> deviceName(ids[0], devices)
    2 -> "${deviceName(ids[0], devices)} and ${deviceName(ids[1], devices)}"
    else -> "${ids.size} speakers"
}

fun describeDuration(seconds: Int): String = when {
    seconds < 60 -> "$seconds s"
    seconds % 60 == 0 -> describeOffset(seconds / 60)
    else -> "${seconds / 60} min ${seconds % 60} s"
}

fun deviceName(id: String, devices: List<Device>) = devices.firstOrNull { it.id == id }?.name ?: "a removed device"

fun describeCommand(cmd: DeviceCommand, name: String): String = when (cmd.capability) {
    "OnOff" -> if (cmd.bool("on") == true) "Turn on $name" else "Turn off $name"
    "Brightness" -> "Set $name to ${cmd.int("brightness")}%"
    "ColorTemperature" -> "Set $name to ${cmd.int("kelvin")} K"
    "ColorRgb" -> {
        val hex = cmd.string("hex").orEmpty()
        "Set $name to ${ColorChoices.firstOrNull { it.second.equals(hex, true) }?.first?.lowercase() ?: hex}"
    }
    "Thermostat" -> {
        val mode = cmd.string("mode")
        val target = cmd.double("target")?.let { "${it.pretty()}°" }
        when {
            mode == "off" -> "Turn off $name"
            mode != null && target != null -> "Set $name to $mode, $target"
            else -> "Set $name to ${target ?: mode}"
        }
    }
    "OpenClose" -> when (val p = cmd.int("percent")) {
        null -> when (cmd.string("action")) {
            "open" -> "Open $name"
            "close" -> "Close $name"
            else -> "Stop $name"
        }
        0 -> "Close $name"
        100 -> "Open $name"
        else -> "Open $name to $p%"
    }
    "Lock" -> if (cmd.bool("locked") == true) "Lock $name" else "Unlock $name"
    "Volume" -> when {
        cmd.int("level") != null -> "Set $name volume to ${cmd.int("level")}%"
        cmd.bool("muted") == true -> "Mute $name"
        else -> "Unmute $name"
    }
    "Media" -> when (cmd.string("action")) {
        "play" -> "Resume $name"
        "pause" -> "Pause $name"
        else -> "Stop $name"
    }
    else -> "${cmd.capability} on $name"
}

/** What can be read from a device, for device triggers and conditions. */
data class AttributeInfo(
    val key: String,
    val label: String,
    val kind: Kind,
    val unit: String = "",
    /** For [Kind.Bool]: (event when true, event when false, state when true, state when false). */
    val phrases: List<String> = emptyList(),
    val choices: List<String> = emptyList(),
) {
    enum class Kind { Bool, Number, Choice }

    val trueLabel get() = phrases.getOrNull(2).orEmpty().removePrefix("is ").replaceFirstChar { it.uppercase() }
    val falseLabel get() = phrases.getOrNull(3).orEmpty().removePrefix("is ").replaceFirstChar { it.uppercase() }
}

private fun bool(key: String, label: String, vararg phrases: String) = AttributeInfo(key, label, AttributeInfo.Kind.Bool, phrases = phrases.toList())
private fun number(key: String, label: String, unit: String) = AttributeInfo(key, label, AttributeInfo.Kind.Number, unit)

fun sensorAttribute(kind: String): AttributeInfo? = when (kind) {
    "motion" -> bool("motion", "Motion", "detects motion", "detects no motion", "motion detected", "no motion")
    "contact" -> bool("contact", "Door / window", "opens", "closes", "is open", "is closed")
    "temperature" -> number("temperature", "Temperature", "°")
    "humidity" -> number("humidity", "Humidity", "%")
    "pm25" -> number("pm25", sensorLabel("pm25"), " µg/m³")
    "power" -> number("power", "Power", " W")
    "battery" -> number("battery", "Battery", "%")
    else -> null
}

fun Device.attributes(): List<AttributeInfo> = buildList {
    if (cap<OnOff>() != null) add(bool("on", "Power", "turns on", "turns off", "is on", "is off"))
    if (cap<Brightness>() != null) add(number("brightness", "Brightness", "%"))
    if (cap<ColorTemperature>() != null) add(number("kelvin", "White", " K"))
    if (cap<OpenClose>() != null) add(number("position", "Position", "% open"))
    if (cap<Lock>() != null) add(bool("locked", "Lock", "locks", "unlocks", "is locked", "is unlocked"))
    cap<Thermostat>()?.let { t ->
        add(AttributeInfo("mode", "Mode", AttributeInfo.Kind.Choice, choices = t.modes))
        add(number("target", "Set to", "°"))
        if (t.state.ambient != null) add(number("ambient", "Room temperature", "°"))
    }
    sensors.mapNotNull { sensorAttribute(it.state.kind) }.forEach { a -> if (none { it.key == a.key }) add(a) }
    add(bool("online", "Connection", "comes online", "goes offline", "is online", "is offline"))
}

fun attributeInfo(device: Device?, key: String): AttributeInfo? =
    device?.attributes()?.firstOrNull { it.key == key } ?: sensorAttribute(key)

/** "Hall sensor detects motion", "Living room temperature rises above 25°". */
fun describeMatch(m: StateMatch, devices: List<Device>, asEvent: Boolean): String {
    val device = devices.firstOrNull { it.id == m.deviceId }
    val name = device?.name ?: "A removed device"
    val info = attributeInfo(device, m.attribute)
    return when (info?.kind) {
        AttributeInfo.Kind.Bool -> {
            val wanted = (m.value.booleanOrNull ?: true) == (m.op != "ne")
            val i = (if (asEvent) 0 else 2) + (if (wanted) 0 else 1)
            "$name ${info.phrases[i]}"
        }
        AttributeInfo.Kind.Number -> {
            val v = "${m.value.doubleOrNull?.pretty() ?: m.value.content}${info.unit}"
            val what = "$name ${info.label.lowercase()}"
            when (m.op) {
                "gt" -> if (asEvent) "$what rises above $v" else "$what is above $v"
                "lt" -> if (asEvent) "$what drops below $v" else "$what is below $v"
                "ne" -> "$what isn't $v"
                else -> if (asEvent) "$what reaches $v" else "$what is $v"
            }
        }
        AttributeInfo.Kind.Choice -> {
            val what = "$name ${info.label.lowercase()}"
            if (m.op == "ne") "$what isn't ${m.value.content}"
            else if (asEvent) "$what changes to ${m.value.content}" else "$what is ${m.value.content}"
        }
        null -> "$name ${m.attribute} ${opSymbol(m.op)} ${m.value.content}"
    }
}

private fun opSymbol(op: String) = when (op) {
    "gt" -> ">"
    "lt" -> "<"
    "ne" -> "≠"
    else -> "="
}

private val hm = DateTimeFormatter.ofPattern("HH:mm")
private val dayMonth = DateTimeFormatter.ofPattern("d MMM")

/** "today at 16:42", "yesterday at 07:00", "tomorrow at 07:00", "3 Dec at 07:00". */
fun relativeTime(iso: String, now: Instant, zone: ZoneId): String {
    val at = runCatching { Instant.parse(iso) }.getOrNull() ?: return iso
    val local = at.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val day = when (local.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        today.plusDays(1) -> "tomorrow"
        else -> local.format(dayMonth)
    }
    return "$day at ${local.format(hm)}"
}

/** The line under an automation's name, e.g. "Ran today at 16:42 · next tomorrow at 07:00". */
fun automationMeta(a: Automation, now: Instant, zone: ZoneId): String {
    val last = when {
        a.lastRunAt == null -> "Hasn't run yet"
        a.lastStatus == "error" -> "Failed ${relativeTime(a.lastRunAt, now, zone)}"
        else -> "Ran ${relativeTime(a.lastRunAt, now, zone)}"
    }
    if (!a.enabled || a.nextRunAt == null) return last
    return "$last · next ${relativeTime(a.nextRunAt, now, zone)}"
}
