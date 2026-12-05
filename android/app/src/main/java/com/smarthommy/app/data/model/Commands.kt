package com.smarthommy.app.data.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToInt

/** Commands the backend accepts at POST /devices/:id/commands. */
sealed interface Command {
    val capability: String

    fun toJson(): JsonObject = buildJsonObject {
        put("capability", capability)
        putJsonObject("params") { params(this) }
    }

    fun params(b: kotlinx.serialization.json.JsonObjectBuilder)

    data class SetOn(val on: Boolean) : Command {
        override val capability = "OnOff"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) { b.put("on", on) }
    }

    data class SetBrightness(val brightness: Int) : Command {
        override val capability = "Brightness"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) { b.put("brightness", brightness.coerceIn(0, 100)) }
    }

    data class SetColorTemperature(val kelvin: Int) : Command {
        override val capability = "ColorTemperature"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) { b.put("kelvin", kelvin) }
    }

    data class SetColor(val hex: String) : Command {
        override val capability = "ColorRgb"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) { b.put("hex", hex) }
    }

    data class SetThermostat(val target: Double? = null, val mode: String? = null) : Command {
        override val capability = "Thermostat"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) {
            target?.let { b.put("target", it) }
            mode?.let { b.put("mode", it) }
        }
    }

    data class SetPosition(val percent: Int? = null, val action: String? = null) : Command {
        override val capability = "OpenClose"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) {
            percent?.let { b.put("percent", it.coerceIn(0, 100)) }
            action?.let { b.put("action", it) }
        }
    }

    data class SetVolume(val level: Int? = null, val muted: Boolean? = null) : Command {
        override val capability = "Volume"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) {
            level?.let { b.put("level", it.coerceIn(0, 100)) }
            muted?.let { b.put("muted", it) }
        }
    }

    /** action: "play" | "pause" | "stop". */
    data class MediaAction(val action: String) : Command {
        override val capability = "Media"
        override fun params(b: kotlinx.serialization.json.JsonObjectBuilder) { b.put("action", action) }
    }
}

/**
 * Optimistically apply a command, so the UI responds instantly. Same rules as the
 * backend's applyCommand; the server's reply (and live events) confirm or correct it.
 */
fun Device.applying(cmd: Command): Device = copy(
    capabilities = capabilities.map { c ->
        when {
            cmd is Command.SetOn && c is OnOff -> c.copy(state = OnOff.State(cmd.on))
            cmd is Command.SetBrightness && c is Brightness -> c.copy(state = Brightness.State(cmd.brightness.coerceIn(0, 100)))
            cmd is Command.SetColorTemperature && c is ColorTemperature -> c.copy(state = ColorTemperature.State(cmd.kelvin))
            cmd is Command.SetColor && c is ColorRgb -> c.copy(state = ColorRgb.State(cmd.hex.uppercase()))
            (cmd is Command.SetBrightness || cmd is Command.SetColorTemperature || cmd is Command.SetColor) && c is OnOff ->
                c.copy(state = OnOff.State(true))
            cmd is Command.SetThermostat && c is Thermostat -> c.copy(
                state = c.state.copy(mode = cmd.mode ?: c.state.mode, target = cmd.target ?: c.state.target),
            )
            cmd is Command.SetPosition && c is OpenClose -> c.copy(
                state = OpenClose.State(
                    cmd.percent ?: when (cmd.action) {
                        "open" -> 100
                        "close" -> 0
                        else -> c.state.percent
                    },
                ),
            )
            cmd is Command.SetVolume && c is Volume -> c.copy(
                state = Volume.State(
                    level = cmd.level?.coerceIn(0, 100) ?: c.state.level,
                    // Turning the volume up unmutes, as on the speaker itself.
                    muted = cmd.muted ?: if (cmd.level != null && cmd.level > 0) false else c.state.muted,
                ),
            )
            cmd is Command.MediaAction && c is Media -> when {
                cmd.action == "stop" -> c.copy(state = Media.State("idle"))
                c.state.status == "idle" -> c // nothing loaded to play or pause
                else -> c.copy(state = c.state.copy(status = if (cmd.action == "play") "playing" else "paused"))
            }
            else -> c
        }
    },
)

/** Rounds a thermostat target to the device's step and clamps it to its range. */
fun Thermostat.Range.snap(value: Double): Double {
    val steps = ((value - min) / step).roundToInt()
    return (min + steps * step).coerceIn(min, max).let { (it * 100).roundToInt() / 100.0 }
}
