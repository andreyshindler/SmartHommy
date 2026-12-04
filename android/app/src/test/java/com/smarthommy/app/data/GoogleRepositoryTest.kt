package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.ui.google.statusLine
import com.smarthommy.app.ui.google.summary
import com.smarthommy.app.ui.google.visibilitySummary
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
import java.time.Instant
import java.time.ZoneId

class GoogleRepositoryTest {
    private val server = MockWebServer()
    private lateinit var repo: GoogleRepository

    @Before
    fun setUp() {
        server.start()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .client(OkHttpClient())
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repo = GoogleRepository { api }
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private suspend fun load() {
        json(TestData.GOOGLE_JSON)
        repo.refresh()
        server.takeRequest()
    }

    @Test
    fun `refresh reads the link status`() = runTest {
        load()
        val status = repo.state.value.status!!
        assertTrue(status.linked)
        assertEquals(listOf("d5"), status.hiddenDeviceIds)
        assertEquals(listOf("d6", "d7"), status.unsupportedDeviceIds)
        assertEquals("Linked", repo.state.value.summary())
    }

    @Test
    fun `an older server without the endpoint shows as unavailable`() = runTest {
        json("""{"error":"not_found","message":"Not found"}""", 404)
        repo.refresh()
        assertEquals("Unavailable", repo.state.value.summary())
    }

    @Test
    fun `hiding a device sends the whole list`() = runTest {
        load()
        json("""{"hiddenDeviceIds":["d5","d1"],"hiddenSceneIds":[]}""")
        assertNull(repo.setDeviceVisible("d1", false))
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/google", request.url.encodedPath)
        assertEquals("""{"hiddenDeviceIds":["d5","d1"]}""", request.body?.utf8())
        assertEquals(listOf("d5", "d1"), repo.state.value.status!!.hiddenDeviceIds)
    }

    @Test
    fun `showing a scene again and a refused change rolls back`() = runTest {
        load()
        json("""{"hiddenDeviceIds":["d5"],"hiddenSceneIds":["s1"]}""")
        assertNull(repo.setSceneVisible("s1", false))
        server.takeRequest()
        json("""{"error":"bad_request","message":"Nope"}""", 400)
        val failure = repo.setDeviceVisible("d5", true)
        assertEquals("Couldn't change what Google sees: Nope", failure)
        val status = repo.state.value.status!!
        assertEquals(listOf("d5"), status.hiddenDeviceIds)
        assertEquals(listOf("s1"), status.hiddenSceneIds)
    }

    @Test
    fun `sync and unlink report how it went`() = runTest {
        load()
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"ok":true}""").build())
        assertEquals("Google is updating its device list", repo.sync())
        assertEquals("/api/v1/google/sync", server.takeRequest().url.encodedPath)
        assertFalse(repo.state.value.syncing)

        json("""{"error":"sync_failed","message":"Google said: Requested entity was not found."}""", 409)
        assertEquals("Couldn't sync with Google: Google said: Requested entity was not found.", repo.sync())
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(204).build())
        assertEquals("Unlinked from Google", repo.unlink())
        val unlink = server.takeRequest()
        assertEquals("DELETE", unlink.method)
        assertEquals("/api/v1/google/link", unlink.url.encodedPath)
        assertFalse(repo.state.value.status!!.linked)
        assertEquals("Not linked", repo.state.value.summary())
    }

    @Test
    fun `status and summary lines`() {
        val status = AppJson.decodeFromString<com.smarthommy.app.data.model.GoogleStatus>(TestData.GOOGLE_JSON)
        val now = Instant.parse("2026-12-04T12:00:00Z")
        val london = ZoneId.of("Europe/London")
        assertEquals("Linked 2 Dec at 18:04 · last used today at 11:41", statusLine(status, now, london))
        assertEquals(
            "Your server is ready. Finish in the Google Home app.",
            statusLine(status.copy(linked = false), now, london),
        )
        assertEquals(
            "Google can control 4 of 5 devices and 2 scenes. Turn one off and it disappears from Google Home.",
            visibilitySummary(4, 5, 2),
        )
        assertTrue(visibilitySummary(3, 3, 1).startsWith("Google can control all 3 devices and 1 scene."))
        assertTrue(visibilitySummary(0, 0, 0).startsWith("Google can control no devices and no scenes."))
    }
}
