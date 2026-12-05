package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.ui.presence.anyoneHomeText
import com.smarthommy.app.ui.presence.summary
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

class PresenceRepositoryTest {
    private class FakePlatform : PresencePlatform {
        override val phoneId = "p-me"
        override val deviceName = "Pixel 9"
        override var enabled = false
        var location = true
        var background = true
        var watching: Triple<Double, Double, Float>? = null
        var failWatch = false
        override fun hasLocation() = location
        override fun hasBackgroundLocation() = background
        override suspend fun watch(latitude: Double, longitude: Double, radiusMeters: Float) {
            if (failWatch) error("Location is off")
            watching = Triple(latitude, longitude, radiusMeters)
        }
        override suspend fun stopWatching() {
            watching = null
        }
    }

    private val server = MockWebServer()
    private val platform = FakePlatform()
    private lateinit var repo: PresenceRepository
    private val home = 51.5 to -0.12

    @Before
    fun setUp() {
        server.start()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repo = PresenceRepository({ api }, platform)
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `refresh reads who's home and leaves the geofence alone while off`() = runTest {
        json(TestData.PRESENCE_JSON)
        repo.refresh(home)
        val s = repo.state.value
        assertEquals("/api/v1/presence", server.takeRequest().target)
        assertEquals(false, s.thisPhone!!.home)
        assertEquals(true, s.status!!.anyoneHome)
        assertNull(platform.watching)
        assertEquals("Off", s.summary())
        assertEquals("Someone's home", anyoneHomeText(s.status!!.anyoneHome))
    }

    @Test
    fun `turning on needs a home location and permission, then watches a circle around home`() = runTest {
        assertEquals("Set your home's location first (Settings → Location).", repo.enable(null))
        platform.location = false
        assertEquals("SmartHommy needs your location to notice when you get home.", repo.enable(home))
        assertFalse(platform.enabled)

        platform.location = true
        assertNull(repo.enable(home))
        assertTrue(platform.enabled)
        assertEquals(Triple(51.5, -0.12, 150f), platform.watching)
        assertEquals("On", repo.state.value.summary())
        // Nothing is sent until the system says which side of the circle the phone is on.
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `turning on without background location still starts but asks for more`() = runTest {
        platform.background = false
        assertNull(repo.enable(home))
        assertTrue(repo.state.value.enabled)
        assertFalse(repo.state.value.working)
        assertEquals("Needs permission", repo.state.value.summary())
    }

    @Test
    fun `a failed start turns it back off`() = runTest {
        platform.failWatch = true
        assertEquals("Couldn't start: Location is off", repo.enable(home))
        assertFalse(platform.enabled)
        assertFalse(repo.state.value.enabled)
    }

    @Test
    fun `refresh puts the geofence back when on`() = runTest {
        platform.enabled = true
        json(TestData.PRESENCE_JSON)
        repo.refresh(home)
        assertEquals(Triple(51.5, -0.12, 150f), platform.watching)
    }

    @Test
    fun `reports only home or away under this phone's id`() = runTest {
        json(TestData.PRESENCE_JSON.replace("\"home\": false", "\"home\": true"))
        assertNull(repo.report(true))
        val put = server.takeRequest()
        assertEquals("PUT" to "/api/v1/presence/phones/p-me", put.method to put.target)
        assertEquals("""{"name":"Pixel 9","home":true}""", put.body!!.utf8())
        assertEquals(true, repo.state.value.thisPhone!!.home)
    }

    @Test
    fun `turning off stops watching and removes this phone`() = runTest {
        platform.enabled = true
        platform.watching = Triple(1.0, 2.0, 150f)
        json("""{"anyoneHome": true, "phones": [{"id": "p-sam", "name": "Sam's phone", "home": true, "updatedAt": "2026-12-04T11:02:00Z"}]}""")
        assertNull(repo.disable())
        assertFalse(platform.enabled)
        assertNull(platform.watching)
        val delete = server.takeRequest()
        assertEquals("DELETE" to "/api/v1/presence/phones/p-me", delete.method to delete.target)
        assertNull(repo.state.value.thisPhone)

        // Already gone on the server is fine.
        json("""{"error":"not_found","message":"Phone not found"}""", 404)
        assertNull(repo.remove("p-old"))
        json("""{"error":"internal","message":"Boom"}""", 500)
        assertEquals("Couldn't remove the phone: Boom", repo.remove("p-sam"))
    }
}
