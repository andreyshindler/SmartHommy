package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.HomeResponse
import com.smarthommy.app.data.model.UnknownCapability
import com.smarthommy.app.ui.home.asOfText
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class HomeCacheTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `round-trips every device, also capabilities this app doesn't know`() = runTest {
        val strange = """{"id": "d9", "integrationId": "tuya", "externalId": "x", "name": "Fountain", "kind": "other", "online": true,
            "capabilities": [{"type": "Pump", "state": {"speed": 3}}]}"""
        val home = AppJson.decodeFromString<HomeResponse>(
            TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON, TestData.HEATER_JSON, TestData.SENSOR_JSON, strange),
        )
        val file = folder.newFile("home.json")
        FileHomeCache(file).write(HomeSnapshot(99L, home.rooms, home.devices, home.integrations))

        // A fresh instance reads the file, not memory.
        val back = FileHomeCache(file).read()!!
        assertEquals(99L, back.savedAt)
        assertEquals(home.rooms, back.rooms)
        assertEquals(home.devices, back.devices)
        val pump = back.devices.single { it.id == "d9" }.capabilities.single() as UnknownCapability
        assertEquals("Pump", pump.type)
        assertEquals(home.devices.single { it.id == "d9" }.capabilities.single(), pump)
    }

    @Test
    fun `a missing or unreadable file is no cache`() = runTest {
        assertNull(FileHomeCache(folder.root.resolve("nothing.json")).read())
        val bad = folder.newFile("bad.json").apply { writeText("{not json") }
        assertNull(FileHomeCache(bad).read())
        val cache = FileHomeCache(folder.root.resolve("gone.json"))
        cache.write(HomeSnapshot(1L, emptyList(), emptyList()))
        cache.clear()
        assertNull(FileHomeCache(folder.root.resolve("gone.json")).read())
    }

    @Test
    fun `as-of text`() {
        val now = LocalDateTime.of(2026, 12, 4, 12, 0)
        val utc: ZoneId = ZoneOffset.UTC
        fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("as of 09:05", asOfText(at(4, 9, 5), now, utc))
        assertEquals("as of yesterday, 23:10", asOfText(at(3, 23, 10), now, utc))
        assertEquals("as of 1 Dec, 08:00", asOfText(at(1, 8, 0), now, utc))
        assertNull(asOfText(null, now, utc))
    }
}
