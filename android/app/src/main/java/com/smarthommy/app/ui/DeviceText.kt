package com.smarthommy.app.ui

import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Lock
import com.smarthommy.app.data.model.Media
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.model.OpenClose
import com.smarthommy.app.data.model.Sensor
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.Volume

/** Formats a number without a trailing ".0". */
fun Double.pretty(): String = if (this % 1.0 == 0.0) toLong().toString() else "%.1f".format(this)

fun Sensor.State.display(): String = when (kind) {
    "motion" -> if (flag == true) "Detected" else "Clear"
    "contact" -> if (flag == true) "Open" else "Closed"
    "temperature" -> "${number?.pretty() ?: "–"}°"
    else -> "${number?.pretty() ?: "–"}${unit?.let { if (it == "%") "%" else " $it" } ?: ""}"
}

fun sensorLabel(kind: String): String = when (kind) {
    "pm25" -> "PM2.5"
    else -> kind.replaceFirstChar { it.uppercase() }
}

/** Is the device "on" for the purpose of its tile highlight and toggle? Null if it can't be switched. */
fun Device.isOn(): Boolean? = cap<OnOff>()?.state?.on ?: cap<Thermostat>()?.let { it.state.mode != "off" }

/** What a tap on the device's tile (or widget button, or Quick Settings tile) sends. */
fun Device.toggleCommand(): com.smarthommy.app.data.model.Command = if (cap<OnOff>() != null) {
    com.smarthommy.app.data.model.Command.SetOn(isOn() != true)
} else {
    com.smarthommy.app.data.model.Command.SetThermostat(mode = if (isOn() == true) "off" else "heat")
}

fun Device.canToggle(): Boolean = cap<OnOff>() != null || cap<Thermostat>()?.modes?.contains("off") == true

/** One-line status under the device name, like "On · 80%" or "Heating to 22°". */
fun Device.statusLine(): String {
    if (!online) return "Offline"
    cap<Thermostat>()?.let { t ->
        return if (t.state.mode == "off") "Off" else "Heating to ${t.state.target.pretty()}°"
    }
    cap<OpenClose>()?.let { o ->
        return when (o.state.percent) {
            0 -> "Closed"
            100 -> "Open"
            else -> "Open · ${o.state.percent}%"
        }
    }
    cap<Lock>()?.let { return if (it.state.locked) "Locked" else "Unlocked" }
    cap<Media>()?.let { m -> return speakerStatus(m.state, cap<Volume>()?.state) }
    val on = cap<OnOff>()?.state?.on
    if (on != null) {
        if (!on) return "Off"
        val extra = cap<Brightness>()?.let { "${it.state.brightness}%" }
            ?: sensors.firstOrNull { it.state.kind == "power" }?.state?.number?.let { "${it.pretty()} W" }
        return if (extra != null) "On · $extra" else "On"
    }
    val s = sensors.filter { it.state.kind != "battery" }
    return if (s.isEmpty()) "Online" else s.take(2).joinToString(" · ") { it.state.display() }
}

/** "Playing · Bohemian Rhapsody", "Paused · Spotify", "Idle · 40%", "Idle · Muted". */
fun speakerStatus(media: Media.State, volume: Volume.State?): String {
    val what = media.title ?: media.app
    val status = when (media.status) {
        "playing" -> "Playing"
        "paused" -> "Paused"
        "buffering" -> "Loading"
        else -> "Idle"
    }
    val detail = if (media.status == "idle" || what == null) {
        volume?.let { if (it.muted) "Muted" else "${it.level}%" }
    } else {
        what
    }
    return listOfNotNull(status, detail).joinToString(" · ")
}

/** "Bohemian Rhapsody — Queen", or the app when there's no title; null when nothing is loaded. */
fun Media.State.nowPlaying(): String? = when {
    status == "idle" -> null
    title != null -> listOfNotNull(title, artist).joinToString(" — ")
    else -> app
}
