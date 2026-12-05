package com.smarthommy.app.data

import com.smarthommy.app.data.model.Action
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.FirebaseSettings
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.ui.notifications.summary
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class PushRepositoryTest {
    private class FakePlatform : PushPlatform {
        var allowed = true
        var startedWith: FirebaseSettings? = null
        var deleted = false
        override fun notificationsAllowed() = allowed
        override suspend fun token(settings: FirebaseSettings): String {
            startedWith = settings
            return "fcm-token-1"
        }
        override suspend fun deleteToken() {
            deleted = true
        }
        override val deviceName = "Pixel 9"
    }

    private val server = MockWebServer()
    private val platform = FakePlatform()
    private lateinit var repo: PushRepository

    @Before
    fun setUp() {
        server.start()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repo = PushRepository({ api }, platform)
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private val phone = """{"id":"0123456789abcdef","name":"Pixel 9","createdAt":"2026-12-05T10:00:00Z","lastSeenAt":"2026-12-05T10:00:00Z"}"""

    @Test
    fun `starts Firebase with the server's settings and registers this phone`() = runTest {
        json(TestData.PUSH_JSON)
        json(phone)
        repo.refresh()
        assertEquals("/api/v1/push", server.takeRequest().target)
        val register = server.takeRequest()
        assertEquals("POST" to "/api/v1/push/devices", register.method to register.target)
        assertEquals("""{"token":"fcm-token-1","name":"Pixel 9"}""", register.body!!.utf8())
        assertEquals("smarthommy-push", platform.startedWith!!.projectId)
        val s = repo.state.value
        assertTrue(s.on)
        assertEquals("On", s.summary())
        assertEquals(listOf("Tablet", "Pixel 9"), s.status!!.devices.map { it.name })
    }

    @Test
    fun `without permission it doesn't register, and says off`() = runTest {
        platform.allowed = false
        json(TestData.PUSH_JSON)
        repo.refresh()
        server.takeRequest()
        assertEquals(1, server.requestCount)
        assertNull(platform.startedWith)
        assertFalse(repo.state.value.on)
        assertEquals("Off", repo.state.value.summary())
    }

    @Test
    fun `not set up on the server`() = runTest {
        json("""{"configured":false,"firebase":null,"devices":[]}""")
        repo.refresh()
        assertEquals("Set up", repo.state.value.summary())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `turning notifications off in the system settings unregisters this phone`() = runTest {
        json(TestData.PUSH_JSON)
        json(phone)
        repo.refresh()
        repeat(2) { server.takeRequest() }

        platform.allowed = false
        server.enqueue(MockResponse.Builder().code(204).build())
        repo.permissionChanged()
        val off = server.takeRequest()
        assertEquals("/api/v1/push/devices/unregister", off.target)
        assertEquals("""{"token":"fcm-token-1"}""", off.body!!.utf8())
        assertTrue(platform.deleted)
        assertFalse(repo.state.value.on)
        assertEquals(listOf("Tablet"), repo.state.value.status!!.devices.map { it.name })
    }

    @Test
    fun `test and remove report how it went`() = runTest {
        json(TestData.PUSH_JSON)
        json(phone)
        repo.refresh()
        repeat(2) { server.takeRequest() }

        json("""{"sent":2}""")
        assertEquals("Sent to 2 phones", repo.sendTest())
        json("""{"error":"bad_request","message":"Firebase refused the message (403)"}""", 400)
        assertEquals("Couldn't send: Firebase refused the message (403)", repo.sendTest())

        server.enqueue(MockResponse.Builder().code(204).build())
        assertNull(repo.remove("fedcba9876543210"))
        repeat(2) { server.takeRequest() }
        assertEquals("DELETE" to "/api/v1/push/devices/fedcba9876543210", server.takeRequest().let { it.method to it.target })
        assertEquals(listOf("Pixel 9"), repo.state.value.status!!.devices.map { it.name })
    }

    @Test
    fun `a notify step round-trips`() {
        val action = Action.Notify("Door open", title = null)
        val json = AppJson.encodeToString(Action.serializer(), action)
        assertEquals("""{"type":"notify","message":"Door open"}""", json)
        assertEquals(action, AppJson.decodeFromString(Action.serializer(), """{"type":"notify","message":"Door open"}"""))
    }
}
