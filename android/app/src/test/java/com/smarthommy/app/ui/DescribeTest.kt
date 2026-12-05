package com.smarthommy.app.ui

import com.smarthommy.app.data.TestData
import com.smarthommy.app.data.model.Action
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.AutomationsResponse
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Condition
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Media
import com.smarthommy.app.data.model.applying
import com.smarthommy.app.data.model.ScenesResponse
import com.smarthommy.app.data.model.Trigger
import com.smarthommy.app.data.model.toDeviceCommand
import com.smarthommy.app.ui.automations.AutomationDraft
import com.smarthommy.app.ui.automations.attributes
import com.smarthommy.app.ui.automations.automationMeta
import com.smarthommy.app.ui.automations.command
import com.smarthommy.app.ui.automations.describeAction
import com.smarthommy.app.ui.automations.describeCommand
import com.smarthommy.app.ui.automations.describeCondition
import com.smarthommy.app.ui.automations.describeDays
import com.smarthommy.app.ui.automations.describeTrigger
import com.smarthommy.app.ui.automations.describeWhen
import com.smarthommy.app.ui.automations.firstCommand
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class DescribeTest {
    private val lamp = AppJson.decodeFromString<Device>(TestData.LAMP_JSON)
    private val heater = AppJson.decodeFromString<Device>(TestData.HEATER_JSON)
    private val blinds = AppJson.decodeFromString<Device>(TestData.BLIND_JSON)
    private val sensor = AppJson.decodeFromString<Device>(TestData.SENSOR_JSON)
    private val devices = listOf(lamp, heater, blinds, sensor)
    private val automations = AppJson.decodeFromString<AutomationsResponse>(TestData.AUTOMATIONS_JSON).automations
    private val scenes = AppJson.decodeFromString<ScenesResponse>(TestData.SCENES_JSON).scenes

    @Test
    fun days() {
        assertEquals("every day", describeDays(null))
        assertEquals("every day", describeDays((0..6).toList()))
        assertEquals("on weekdays", describeDays(listOf(5, 4, 3, 2, 1)))
        assertEquals("at weekends", describeDays(listOf(0, 6)))
        assertEquals("on Mon, Wed, Sun", describeDays(listOf(0, 3, 1)))
    }

    @Test
    fun triggers() {
        assertEquals("15 min before sunset every day", describeTrigger(automations[0].trigger, devices))
        assertEquals("Hall sensor detects motion", describeTrigger(automations[1].trigger, devices))
        assertEquals("At 07:00 on weekdays", describeTrigger(automations[2].trigger, devices))
        assertEquals("1 h 30 min after sunrise at weekends", describeTrigger(Trigger.Sun("sunrise", 90, listOf(6, 0)), devices))
        assertEquals(
            "Hall sensor detects no motion for 10 min",
            describeTrigger(Trigger.DeviceState("d6", "motion", "eq", JsonPrimitive(false), forMinutes = 10), devices),
        )
        assertEquals(
            "Bedroom heater temperature rises above 25°",
            describeTrigger(Trigger.DeviceState("d2", "temperature", "gt", JsonPrimitive(25)), devices),
        )
        assertEquals(
            "Desk lamp turns off",
            describeTrigger(Trigger.DeviceState("d1", "on", "ne", JsonPrimitive(true)), devices),
        )
        assertEquals("When the first person gets home", describeTrigger(Trigger.Presence("arrive"), devices))
        assertEquals("When the last person leaves", describeTrigger(Trigger.Presence("leave"), devices))
        assertEquals(
            "Bedroom heater mode changes to off",
            describeTrigger(Trigger.DeviceState("d2", "mode", "eq", JsonPrimitive("off")), devices),
        )
    }

    @Test
    fun conditions() {
        assertEquals("While it's dark", describeCondition(Condition.Sun("down"), devices))
        assertEquals("While someone's home", describeCondition(Condition.Presence("home"), devices))
        assertEquals("While nobody's home", describeCondition(Condition.Presence("away"), devices))
        assertEquals("Between 22:00 and 06:00", describeCondition(Condition.TimeWindow("22:00", "06:00"), devices))
        assertEquals("On Mon, Tue", describeCondition(Condition.OnDays(listOf(1, 2)), devices))
        assertEquals("Bedroom heater room temperature is below 18°", describeCondition(automations[2].conditions[0], devices))
        assertEquals("Blinds position is 50% open", describeCondition(Condition.State("d3", "position", "eq", JsonPrimitive(50)), devices))
    }

    @Test
    fun `card WHEN line keeps device names`() {
        assertEquals("Hall sensor detects motion, while it's dark, between 22:00 and 06:00", describeWhen(automations[1], devices))
        assertEquals("At 07:00 on weekdays, Bedroom heater room temperature is below 18°", describeWhen(automations[2], devices))
    }

    @Test
    fun actions() {
        assertEquals("Set Desk lamp to 30%", describeAction(automations[1].actions[0], devices, scenes))
        assertEquals("Wait 5 min", describeAction(automations[1].actions[1], devices, scenes))
        assertEquals("Notify: “Door open”", describeAction(com.smarthommy.app.data.model.Action.Notify("Door open"), devices, scenes))
        assertEquals("Run Good morning", describeAction(automations[2].actions[0], devices, scenes))
        assertEquals("Run a deleted scene", describeAction(Action.RunScene("gone"), devices, scenes))
        assertEquals("Turn on a removed device", describeAction(Action.Device("gone", Command.SetOn(true).toDeviceCommand()), devices, scenes))
        assertEquals("Wait 1 min 30 s", describeAction(Action.Delay(90), devices, scenes))
    }

    @Test
    fun commands() {
        assertEquals("Set Heater to heat, 21.5°", describeCommand(Command.SetThermostat(21.5, "heat").toDeviceCommand(), "Heater"))
        assertEquals("Turn off Heater", describeCommand(command("Thermostat", "mode" to "off"), "Heater"))
        assertEquals("Close Blinds", describeCommand(Command.SetPosition(0).toDeviceCommand(), "Blinds"))
        assertEquals("Open Blinds to 40%", describeCommand(Command.SetPosition(40).toDeviceCommand(), "Blinds"))
        assertEquals("Set Lamp to amber", describeCommand(Command.SetColor("#f7b538").toDeviceCommand(), "Lamp"))
        assertEquals("Lock Front door", describeCommand(command("Lock", "locked" to true), "Front door"))
    }

    @Test
    fun `attributes follow the device's capabilities`() {
        assertEquals(listOf("on", "brightness", "power", "motion", "online"), lamp.attributes().map { it.key })
        assertEquals(listOf("mode", "target", "ambient", "temperature", "power", "online"), heater.attributes().map { it.key })
        assertEquals(listOf("motion", "battery", "online"), sensor.attributes().map { it.key })
    }

    @Test
    fun `new device steps start by switching on`() {
        assertEquals(command("OnOff", "on" to true), lamp.firstCommand())
        assertEquals(command("Thermostat", "mode" to "heat", "target" to 21.0), heater.firstCommand())
        assertEquals(null, sensor.firstCommand())
    }

    @Test
    fun `an automation can be saved once every device it uses exists`() {
        val a = automations[1]
        val draft = AutomationDraft(a.name, a.enabled, a.trigger, a.conditions, a.actions)
        assertTrue(draft.canSave(devices))
        assertFalse(draft.copy(name = " ").canSave(devices))
        assertFalse(draft.copy(actions = emptyList()).canSave(devices))
        // The motion sensor was removed.
        assertFalse(draft.canSave(devices - sensor))
        assertFalse(draft.copy(trigger = Trigger.DeviceState("", "on", "eq", JsonPrimitive(true))).canSave(devices))
    }

    @Test
    fun meta() {
        val now = Instant.parse("2026-12-04T12:00:00Z")
        val london = ZoneId.of("Europe/London")
        assertEquals("Ran yesterday at 15:47 · next today at 15:46", automationMeta(automations[0], now, london))
        assertEquals("Failed today at 06:12", automationMeta(automations[1], now, london))
        assertEquals("Hasn't run yet", automationMeta(automations[2], now, london))
        // Shown in the phone's zone.
        assertEquals(
            "Ran yesterday at 16:47 · next today at 16:46",
            automationMeta(automations[0], now, ZoneId.of("Europe/Berlin")),
        )
    }

    @Test
    fun speakers() {
        val speaker = AppJson.decodeFromString<Device>(TestData.SPEAKER_JSON)
        val all = devices + speaker
        assertEquals("Playing · Here Comes the Sun", speaker.statusLine())
        assertEquals("Here Comes the Sun — The Beatles", speaker.cap<Media>()!!.state.nowPlaying())
        val idle = speaker.applying(Command.MediaAction("stop"))
        assertEquals("Idle · 40%", idle.statusLine())
        assertEquals(null, idle.cap<Media>()!!.state.nowPlaying())
        assertEquals("Idle · Muted", idle.applying(Command.SetVolume(muted = true)).statusLine())
        assertEquals("Paused · YouTube Music", speakerStatus(Media.State("paused", app = "YouTube Music"), null))

        assertEquals(
            "Say “Dinner's ready” on Kitchen speaker",
            describeAction(Action.Announce(listOf("d8"), "Dinner's ready"), all, scenes),
        )
        assertEquals("Say “…” on Kitchen speaker and Desk lamp", describeAction(Action.Announce(listOf("d8", "d1"), ""), all, scenes))
        assertEquals("Say “Hi” on 3 speakers", describeAction(Action.Announce(listOf("a", "b", "c"), "Hi"), all, scenes))
        assertEquals("Set Kitchen speaker volume to 25%", describeCommand(Command.SetVolume(level = 25).toDeviceCommand(), "Kitchen speaker"))
        assertEquals("Mute Kitchen speaker", describeCommand(Command.SetVolume(muted = true).toDeviceCommand(), "Kitchen speaker"))
        assertEquals("Pause Kitchen speaker", describeCommand(Command.MediaAction("pause").toDeviceCommand(), "Kitchen speaker"))
        assertEquals(command("Volume", "level" to 40), speaker.firstCommand())
    }

    @Test
    fun `an announce step needs a message and speakers that exist`() {
        val speaker = AppJson.decodeFromString<Device>(TestData.SPEAKER_JSON)
        val draft = AutomationDraft("Dinner", trigger = Trigger.Time("18:30"), actions = listOf(Action.Announce(listOf("d8"), " Dinner's ready ", 70)))
        assertTrue(draft.canSave(devices + speaker))
        assertFalse(draft.canSave(devices))
        assertFalse(draft.copy(actions = listOf(Action.Announce(listOf("d8"), "  "))).canSave(devices + speaker))
        assertFalse(draft.copy(actions = listOf(Action.Announce(emptyList(), "Hi"))).canSave(devices + speaker))
        assertEquals(
            """{"type":"announce","deviceIds":["d8"],"message":"Dinner's ready","volume":70}""",
            AppJson.encodeToString(Action.serializer(), draft.toInput().actions[0]),
        )
        assertEquals(
            Action.Announce(listOf("d8"), "Hi"),
            AppJson.decodeFromString(Action.serializer(), """{"type":"announce","deviceIds":["d8"],"message":"Hi"}"""),
        )
    }
}
