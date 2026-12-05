package com.smarthommy.app.quick

import com.smarthommy.app.data.TestData
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.HomeResponse
import com.smarthommy.app.ui.quick.describe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickTest {
    private val devices = AppJson.decodeFromString<HomeResponse>(
        TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON, TestData.HEATER_JSON, TestData.SENSOR_JSON),
    ).devices

    @Test
    fun `tile targets are stored as kind and id`() {
        val lamp = TileTarget.Device("d1", "Desk lamp")
        assertEquals("device:d1", lamp.key())
        assertEquals(lamp, TileTarget.parse("device:d1", "Desk lamp"))
        assertEquals(TileTarget.Scene("s1", "Good morning"), TileTarget.parse(TileTarget.Scene("s1", "Good morning").key(), "Good morning"))
        // Ids can hold colons; junk is no target.
        assertEquals(TileTarget.Device("a:b", ""), TileTarget.parse("device:a:b", null))
        assertNull(TileTarget.parse(null, null))
        assertNull(TileTarget.parse("device:", "x"))
        assertNull(TileTarget.parse("light:d1", "x"))
        assertNull(TileTarget.parse("d1", "x"))
    }

    @Test
    fun `tile rows say what they do`() {
        assertEquals("Not set", null.describe())
        assertEquals("Desk lamp", TileTarget.Device("d1", "Desk lamp").describe())
        assertEquals("Run “Movie night”", TileTarget.Scene("s2", "Movie night").describe())
    }

    @Test
    fun `widget shows favourites, or else switchable devices`() {
        // No favourites: the lamp and heater switch; blinds and sensor don't.
        assertEquals(listOf("d1", "d2"), widgetDevices(devices).map { it.id }.sorted())
        val starred = devices.map { if (it.id == "d6" || it.id == "d3") it.copy(favourite = true) else it }
        assertEquals(listOf("d3", "d6"), widgetDevices(starred).map { it.id }.sorted())
        assertEquals(1, widgetDevices(devices, max = 1).size)
    }
}
