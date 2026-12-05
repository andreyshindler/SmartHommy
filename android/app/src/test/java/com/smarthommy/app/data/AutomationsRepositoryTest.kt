package com.smarthommy.app.data

import com.smarthommy.app.data.model.Action
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.AutomationInput
import com.smarthommy.app.data.model.AutomationsResponse
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Condition
import com.smarthommy.app.data.model.Trigger
import com.smarthommy.app.data.model.toDeviceCommand
import com.smarthommy.app.data.network.ApiService
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class AutomationsRepositoryTest {
    private val server = MockWebServer()
    private lateinit var repo: AutomationsRepository

    @Before
    fun setUp() {
        server.start()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repo = AutomationsRepository { api }
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private suspend fun load() {
        json(TestData.AUTOMATIONS_JSON)
        json(TestData.SCENES_JSON)
        json(TestData.SETTINGS_JSON)
        repo.refresh()
        repeat(3) { server.takeRequest() }
    }

    @Test
    fun `decodes every trigger, condition and action type`() {
        val list = AppJson.decodeFromString<AutomationsResponse>(TestData.AUTOMATIONS_JSON).automations
        assertEquals(Trigger.Sun("sunset", -15), list[0].trigger)
        val motion = list[1].trigger as Trigger.DeviceState
        assertEquals(JsonPrimitive(true), motion.value)
        assertEquals(listOf(Condition.Sun("down"), Condition.TimeWindow("22:00", "06:00")), list[1].conditions)
        assertEquals(Action.Delay(300), list[1].actions[1])
        assertEquals(Trigger.Time("07:00", listOf(1, 2, 3, 4, 5)), list[2].trigger)
        assertEquals(Action.RunScene("s1"), list[2].actions.single())
        assertEquals(JsonPrimitive(18), (list[2].conditions[0] as Condition.State).value)
    }

    @Test
    fun `decodes and encodes arrive and leave`() {
        val a = AppJson.decodeFromString<AutomationsResponse>(
            """{"automations": [{"id": "a4", "name": "Welcome home", "enabled": true,
              "trigger": {"type": "presence", "event": "arrive"}, "conditions": [{"type": "presence", "is": "away"}],
              "actions": [{"type": "notify", "message": "Welcome back"}],
              "lastRunAt": null, "lastStatus": null, "lastError": null, "nextRunAt": null, "problems": []}]}""",
        ).automations.single()
        assertEquals(Trigger.Presence("arrive"), a.trigger)
        assertEquals(Condition.Presence("away"), a.conditions.single())
        assertEquals("""{"type":"presence","event":"leave"}""", AppJson.encodeToString<Trigger>(Trigger.Presence("leave")))
        assertEquals("""{"type":"presence","is":"home"}""", AppJson.encodeToString<Condition>(Condition.Presence("home")))
    }

    @Test
    fun `encodes input the way the server validates it`() {
        val input = AutomationInput(
            name = "Night light",
            trigger = Trigger.Time("22:30"),
            conditions = listOf(Condition.Sun("down"), Condition.OnDays(listOf(0, 6))),
            actions = listOf(Action.Device("d1", Command.SetBrightness(30).toDeviceCommand()), Action.Delay(60)),
        )
        assertEquals(
            """{"name":"Night light","enabled":true,"trigger":{"type":"time","at":"22:30"},""" +
                """"conditions":[{"type":"sun","is":"down"},{"type":"days","days":[0,6]}],""" +
                """"actions":[{"type":"device","deviceId":"d1","command":{"capability":"Brightness","params":{"brightness":30}}},""" +
                """{"type":"delay","seconds":60}]}""",
            AppJson.encodeToString(AutomationInput.serializer(), input),
        )
    }

    @Test
    fun `refresh loads automations, scenes and settings`() = runTest {
        load()
        val s = repo.state.value
        assertTrue(s.loaded)
        assertEquals(3, s.automations.size)
        assertEquals(listOf("Good morning", "Movie night"), s.scenes.map { it.name })
        assertEquals("Europe/London", s.settings?.timeZone)
    }

    @Test
    fun `turning off is undone when the server refuses`() = runTest {
        load()
        json("""{"error":"bad_request","message":"Nope"}""", code = 400)
        val failure = repo.setEnabled("a1", false)
        assertEquals("Nope", failure)
        assertTrue(repo.state.value.automation("a1")!!.enabled)
        assertEquals("""{"enabled":false}""", server.takeRequest().body!!.utf8())
    }

    @Test
    fun `scene run reports devices that didn't respond`() = runTest {
        load()
        json("""{"sceneId":"s2","ok":false,"results":[{"deviceId":"d1","ok":true},{"deviceId":"d3","ok":false,"error":"offline"}]}""")
        assertEquals("Movie night ran, but 1 of 2 devices didn't respond", repo.runScene("s2"))
        assertEquals("/api/v1/scenes/s2/run", server.takeRequest().target)
        assertFalse("s2" in repo.state.value.running)
    }

    @Test
    fun `automation_ran events update the last run`() = runTest {
        load()
        val event = AppJson.parseToJsonElement(
            """{"type":"automation.ran","automationId":"a3","ok":false,"error":"Scene failed","at":"2026-12-04T07:00:00Z","source":"trigger"}""",
        ).jsonObject
        assertEquals("a3", repo.handleEvent(event))
        val a = repo.state.value.automation("a3")!!
        assertEquals("2026-12-04T07:00:00Z", a.lastRunAt)
        assertEquals("error", a.lastStatus)
        assertEquals("Scene failed", a.lastError)
        assertEquals(null, repo.handleEvent(JsonObject(mapOf("type" to JsonPrimitive("device.state")))))
    }

    @Test
    fun `clearing the location sends nulls`() = runTest {
        load()
        json("""{"timeZone":"Europe/London","latitude":null,"longitude":null}""")
        json(TestData.AUTOMATIONS_JSON)
        assertEquals(null, repo.setLocation(null, null))
        assertEquals("""{"latitude":null,"longitude":null}""", server.takeRequest().body!!.utf8())
        assertFalse(repo.state.value.settings!!.hasLocation)
    }
}
