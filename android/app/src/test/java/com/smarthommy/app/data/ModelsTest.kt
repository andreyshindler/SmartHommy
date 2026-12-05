package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.ColorRgb
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Media
import com.smarthommy.app.data.model.Volume
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.model.OpenClose
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.UnknownCapability
import com.smarthommy.app.data.model.applying
import com.smarthommy.app.data.model.snap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsTest {
    private val device = AppJson.decodeFromString<Device>(TestData.LAMP_JSON)

    @Test
    fun `decodes every capability and keeps unknown ones`() {
        assertEquals(true, device.cap<OnOff>()?.state?.on)
        assertEquals(40, device.cap<Brightness>()?.state?.brightness)
        val unknown = device.cap<UnknownCapability>()!!
        assertEquals("Fan", unknown.type)
        assertEquals("3", unknown.raw["speed"].toString())
        assertEquals(2, device.sensors.size)
        assertEquals(12.5, device.sensors[0].state.number!!, 0.0)
        assertEquals(true, device.sensors[1].state.flag)
        assertNull(device.sensors[1].state.number)
    }

    @Test
    fun `ignores unknown device fields`() {
        val d = AppJson.decodeFromString<Device>(TestData.LAMP_JSON.replace("\"online\"", "\"newField\": 1, \"online\""))
        assertEquals("Desk lamp", d.name)
    }

    @Test
    fun `command json matches the backend contract`() {
        assertEquals("""{"capability":"OnOff","params":{"on":false}}""", Command.SetOn(false).toJson().toString())
        assertEquals("""{"capability":"Brightness","params":{"brightness":100}}""", Command.SetBrightness(140).toJson().toString())
        assertEquals("""{"capability":"Thermostat","params":{"mode":"heat"}}""", Command.SetThermostat(mode = "heat").toJson().toString())
        assertEquals("""{"capability":"OpenClose","params":{"action":"stop"}}""", Command.SetPosition(action = "stop").toJson().toString())
    }

    @Test
    fun `optimistic updates mirror the backend`() {
        val off = device.applying(Command.SetOn(false))
        assertEquals(false, off.cap<OnOff>()!!.state.on)

        // Changing brightness or colour turns the light on.
        val dimmed = off.applying(Command.SetBrightness(70))
        assertEquals(70, dimmed.cap<Brightness>()!!.state.brightness)
        assertEquals(true, dimmed.cap<OnOff>()!!.state.on)

        val red = off.applying(Command.SetColor("#ff0000"))
        assertEquals("#FF0000", red.cap<ColorRgb>()!!.state.hex)
        assertEquals(true, red.cap<OnOff>()!!.state.on)
    }

    @Test
    fun `thermostat and cover commands`() {
        val heater = AppJson.decodeFromString<Device>(TestData.HEATER_JSON)
        val t = heater.applying(Command.SetThermostat(target = 23.0)).cap<Thermostat>()!!
        assertEquals(23.0, t.state.target, 0.0)
        assertEquals("heat", t.state.mode)

        val range = t.range
        assertEquals(21.5, range.snap(21.6), 0.0)
        assertEquals(30.0, range.snap(40.0), 0.0)
        assertEquals(5.0, range.snap(-3.0), 0.0)

        val blind = AppJson.decodeFromString<Device>(TestData.BLIND_JSON)
        assertEquals(100, blind.applying(Command.SetPosition(action = "open")).cap<OpenClose>()!!.state.percent)
        assertEquals(30, blind.applying(Command.SetPosition(action = "stop")).cap<OpenClose>()!!.state.percent)
        assertEquals(0, blind.applying(Command.SetPosition(action = "close")).cap<OpenClose>()!!.state.percent)
    }

    @Test
    fun `summary averages online sensors and sums power`() {
        val heater = AppJson.decodeFromString<Device>(TestData.HEATER_JSON)
        val offline = heater.copy(id = "x", online = false)
        val s = summarize(listOf(device, heater, offline))
        assertEquals(1500.0, s.powerWatts!!, 0.0) // 12.5 + 1487.5; the offline copy is ignored
        assertEquals(20.0, s.temperature!!, 0.0) // sensor 20.5 and thermostat ambient 19.5
        assertNull(s.humidity)
        assertEquals(2, s.devicesOnline)
        assertEquals(3, s.devicesTotal)
    }

    @Test
    fun `speakers decode, and volume and playback commands apply like on the server`() {
        val speaker = AppJson.decodeFromString<Device>(TestData.SPEAKER_JSON)
        assertEquals(true, speaker.isSpeaker)
        assertEquals(false, device.isSpeaker)
        assertEquals(Volume.State(40, false), speaker.cap<Volume>()!!.state)
        assertEquals("Here Comes the Sun", speaker.cap<Media>()!!.state.title)

        val muted = speaker.applying(Command.SetVolume(muted = true))
        assertEquals(Volume.State(40, true), muted.cap<Volume>()!!.state)
        assertEquals(Volume.State(60, false), muted.applying(Command.SetVolume(level = 60)).cap<Volume>()!!.state) // louder unmutes
        assertEquals(Volume.State(0, true), muted.applying(Command.SetVolume(level = 0)).cap<Volume>()!!.state)

        val paused = speaker.applying(Command.MediaAction("pause"))
        assertEquals("paused", paused.cap<Media>()!!.state.status)
        assertEquals("Spotify", paused.cap<Media>()!!.state.app)
        val stopped = paused.applying(Command.MediaAction("stop"))
        assertEquals(Media.State("idle"), stopped.cap<Media>()!!.state)
        assertEquals(stopped, stopped.applying(Command.MediaAction("play"))) // nothing loaded to play

        assertEquals("""{"capability":"Volume","params":{"level":100}}""", Command.SetVolume(level = 140).toJson().toString())
        assertEquals("""{"capability":"Media","params":{"action":"stop"}}""", Command.MediaAction("stop").toJson().toString())
    }
}
