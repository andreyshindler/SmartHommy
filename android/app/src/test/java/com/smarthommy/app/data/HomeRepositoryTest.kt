package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.network.ApiService
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class HomeRepositoryTest {
    private val server = MockWebServer()
    private lateinit var repo: HomeRepository

    @Before
    fun setUp() {
        server.start()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repo = HomeRepository { api }
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun event(text: String): JsonObject = AppJson.parseToJsonElement(text).jsonObject

    @Test
    fun `refresh loads and sorts devices`() = runTest {
        json(TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON, TestData.HEATER_JSON))
        repo.refresh()
        val s = repo.state.value
        assertEquals(listOf("Bedroom heater", "Blinds", "Desk lamp"), s.devices.map { it.name })
        assertEquals("Bedroom", s.rooms.single().name)
        assertEquals(1500.0, s.summary.powerWatts!!, 0.0)
        assertEquals("/api/v1/home", server.takeRequest().target)
    }

    @Test
    fun `refresh failure shows the server message`() = runTest {
        json("""{"error":"Internal","message":"Database unavailable"}""", code = 500)
        repo.refresh()
        assertEquals("Database unavailable", repo.state.value.error)
    }

    @Test
    fun `command is applied with the server's reply`() = runTest {
        json(TestData.home(TestData.LAMP_JSON))
        repo.refresh()
        json(TestData.LAMP_JSON.replace("\"brightness\": 40", "\"brightness\": 65"))
        repo.send("d1", Command.SetBrightness(66))

        server.takeRequest()
        val req = server.takeRequest()
        assertEquals("/api/v1/devices/d1/commands", req.target)
        assertEquals("""{"capability":"Brightness","params":{"brightness":66}}""", req.body!!.utf8())
        // The server's value wins over the optimistic one.
        assertEquals(65, repo.state.value.device("d1")!!.cap<Brightness>()!!.state.brightness)
    }

    @Test
    fun `failed command reverts and reports`() = runTest {
        json(TestData.home(TestData.LAMP_JSON))
        repo.refresh()
        json("""{"error":"Bad Gateway","message":"Device is offline"}""", code = 502)
        val message = async(start = CoroutineStart.UNDISPATCHED) { repo.messages.first() }
        repo.send("d1", Command.SetOn(false))

        assertEquals(true, repo.state.value.device("d1")!!.cap<OnOff>()!!.state.on)
        assertEquals("Desk lamp: Device is offline", message.await())
    }

    @Test
    fun `live events update, add and remove devices`() = runTest {
        json(TestData.home(TestData.LAMP_JSON))
        repo.refresh()

        val off = TestData.LAMP_JSON.replace("\"on\": true", "\"on\": false")
        repo.handleEvent(event("""{"type":"device.state","device":$off}"""))
        assertEquals(false, repo.state.value.device("d1")!!.cap<OnOff>()!!.state.on)

        repo.handleEvent(event("""{"type":"device.added","device":${TestData.BLIND_JSON}}"""))
        assertNotNull(repo.state.value.device("d3"))

        repo.handleEvent(event("""{"type":"device.removed","deviceId":"d1"}"""))
        assertNull(repo.state.value.device("d1"))

        repo.handleEvent(event("""{"type":"integration.status","integrationId":"tuya","status":"error","error":"Token expired"}"""))
        assertEquals("Token expired", repo.state.value.integrations.single().error)

        // Unknown or malformed events are ignored.
        repo.handleEvent(event("""{"type":"scene.ran"}"""))
        repo.handleEvent(event("""{"type":"device.state","device":{"id":"broken"}}"""))
        assertEquals(1, repo.state.value.devices.size)
    }
}
