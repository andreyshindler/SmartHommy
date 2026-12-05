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
        repo = HomeRepository({ api })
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

    private suspend fun loadHome() {
        json(TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON, TestData.HEATER_JSON))
        repo.refresh()
        server.takeRequest()
    }

    @Test
    fun `saving a new room creates it and moves the ticked devices in`() = runTest {
        loadHome()
        json("""{"id":"r9","name":"Office","icon":"desk","sortOrder":1}""")
        json(TestData.HEATER_JSON.replace("\"roomId\": \"r1\"", "\"roomId\": \"r9\""))
        json(TestData.LAMP_JSON.replace("\"roomId\": null", "\"roomId\": \"r9\""))

        assertNull(repo.saveRoom(null, " Office ", "desk", setOf("d1", "d2")))

        val create = server.takeRequest()
        assertEquals("POST" to "/api/v1/rooms", create.method to create.target)
        assertEquals("""{"name":"Office","icon":"desk"}""", create.body!!.utf8())
        // Devices go in name order; the blinds weren't ticked and weren't in the room, so they're left alone.
        val heater = server.takeRequest()
        assertEquals("PATCH" to "/api/v1/devices/d2", heater.method to heater.target)
        assertEquals("""{"roomId":"r9"}""", heater.body!!.utf8())
        assertEquals("/api/v1/devices/d1", server.takeRequest().target)
        assertEquals(4, server.requestCount) // the home load, the room and two devices

        val s = repo.state.value
        assertEquals(listOf("Bedroom", "Office"), s.rooms.map { it.name })
        assertEquals("r9", s.device("d1")!!.roomId)
        assertEquals("r9", s.device("d2")!!.roomId)
    }

    @Test
    fun `saving a room moves unticked devices out and reports ones that failed`() = runTest {
        loadHome()
        json("""{"id":"r1","name":"Main bedroom","icon":"bed","sortOrder":0}""")
        json("""{"error":"internal","message":"Boom"}""", 500)

        assertEquals("Saved, but 1 device didn't move. Try again.", repo.saveRoom("r1", "Main bedroom", "bed", emptySet()))
        val update = server.takeRequest()
        assertEquals("PATCH" to "/api/v1/rooms/r1", update.method to update.target)
        val out = server.takeRequest()
        assertEquals("/api/v1/devices/d2", out.target)
        assertEquals("""{"roomId":null}""", out.body!!.utf8())
        assertEquals("Main bedroom", repo.state.value.rooms.single().name)
        assertEquals("r1", repo.state.value.device("d2")!!.roomId)
    }

    @Test
    fun `moving a room sends the new order and puts it back if refused`() = runTest {
        loadHome()
        repo.handleEvent(event("""{"type":"rooms.changed","rooms":[
            {"id":"r1","name":"Bedroom","icon":null,"sortOrder":0},{"id":"r2","name":"Kitchen","icon":"kitchen","sortOrder":1}]}"""))
        json("""{"rooms":[{"id":"r2","name":"Kitchen","icon":"kitchen","sortOrder":0},{"id":"r1","name":"Bedroom","icon":null,"sortOrder":1}]}""")
        assertNull(repo.moveRoom("r2", -1))
        val put = server.takeRequest()
        assertEquals("PUT" to "/api/v1/rooms/order", put.method to put.target)
        assertEquals("""{"ids":["r2","r1"]}""", put.body!!.utf8())
        assertEquals(listOf("Kitchen", "Bedroom"), repo.state.value.rooms.map { it.name })

        // Already first: nothing to do.
        assertNull(repo.moveRoom("r2", -1))
        json("""{"error":"bad_request","message":"List every room exactly once"}""", 400)
        assertEquals("Couldn't move the room: List every room exactly once", repo.moveRoom("r2", 1))
        assertEquals(listOf("Kitchen", "Bedroom"), repo.state.value.rooms.map { it.name })
    }

    @Test
    fun `deleted rooms leave their devices without a room`() = runTest {
        loadHome()
        repo.handleEvent(event("""{"type":"rooms.changed","rooms":[]}"""))
        assertNull(repo.state.value.device("d2")!!.roomId)

        loadHome()
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(repo.deleteRoom("r1"))
        assertEquals("DELETE" to "/api/v1/rooms/r1", server.takeRequest().let { it.method to it.target })
        assertEquals(emptyList<Any>(), repo.state.value.rooms)
        assertNull(repo.state.value.device("d2")!!.roomId)
    }

    @Test
    fun `announcing sends the message and reports why it failed`() = runTest {
        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(repo.announce(listOf("d8"), "  Dinner's ready ", 60))
        val request = server.takeRequest()
        assertEquals("POST" to "/api/v1/devices/announce", request.method to request.target)
        assertEquals("""{"deviceIds":["d8"],"message":"Dinner's ready","volume":60}""", request.body!!.utf8())

        json("""{"error":"Bad Gateway","message":"The home bridge isn’t connected"}""", code = 502)
        assertEquals("The home bridge isn’t connected", repo.announce(listOf("d8"), "Hello"))
        assertEquals("""{"deviceIds":["d8"],"message":"Hello"}""", server.takeRequest().body!!.utf8())
    }

    private class MemoryCache(var saved: HomeSnapshot? = null) : HomeCache {
        override suspend fun read() = saved
        override suspend fun write(snapshot: HomeSnapshot) {
            saved = snapshot
        }
        override suspend fun clear() {
            saved = null
        }
    }

    private fun cachedRepo(cache: HomeCache, now: Long = 1_000L): HomeRepository {
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        return HomeRepository({ api }, cache) { now }
    }

    @Test
    fun `a good load is saved on the phone`() = runTest {
        val cache = MemoryCache()
        val repo = cachedRepo(cache, now = 42L)
        json(TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON))
        repo.refresh()
        assertEquals(42L, cache.saved!!.savedAt)
        assertEquals(listOf("d1", "d3"), cache.saved!!.devices.map { it.id })
        assertEquals(42L, repo.state.value.asOf)
        assertEquals(false, repo.state.value.fromCache)
    }

    @Test
    fun `without the server the saved home is shown, marked offline`() = runTest {
        val saved = AppJson.decodeFromString<com.smarthommy.app.data.model.HomeResponse>(TestData.home(TestData.LAMP_JSON))
        val repo = cachedRepo(MemoryCache(HomeSnapshot(7L, saved.rooms, saved.devices, saved.integrations)))
        json("""{"error":"Bad Gateway","message":"Can't reach the server"}""", code = 502)
        repo.refresh()
        val s = repo.state.value
        assertEquals("Desk lamp", s.devices.single().name)
        assertEquals(true, s.fromCache)
        assertEquals(7L, s.asOf)
        assertEquals(true, s.offline)
        assertEquals("Can't reach the server", s.error)

        // Back online: the server's home replaces it.
        json(TestData.home(TestData.LAMP_JSON, TestData.BLIND_JSON))
        repo.refresh()
        assertEquals(false, repo.state.value.offline)
        assertEquals(false, repo.state.value.fromCache)
        assertEquals(2, repo.state.value.devices.size)
    }

    @Test
    fun `saving keeps live changes but never a stale home, and sign-out forgets it`() = runTest {
        val cache = MemoryCache()
        val repo = cachedRepo(cache, now = 5L)
        json(TestData.home(TestData.LAMP_JSON))
        repo.refresh()
        val off = TestData.LAMP_JSON.replace("\"on\": true", "\"on\": false")
        repo.handleEvent(event("""{"type":"device.state","device":$off}"""))
        repo.save(live = false)
        assertEquals(true, cache.saved!!.devices.single().cap<OnOff>()!!.state.on)
        repo.save(live = true)
        assertEquals(false, cache.saved!!.devices.single().cap<OnOff>()!!.state.on)

        repo.clear()
        assertNull(cache.saved)
        assertEquals(emptyList<Any>(), repo.state.value.devices)
    }
}
