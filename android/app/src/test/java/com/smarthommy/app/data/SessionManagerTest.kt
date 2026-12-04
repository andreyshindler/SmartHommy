package com.smarthommy.app.data

import com.smarthommy.app.data.network.ApiClient
import com.smarthommy.app.data.session.SessionManager
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.data.session.SessionStore
import com.smarthommy.app.data.session.StoredSession
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class MemoryStore(var saved: StoredSession? = null) : SessionStore {
    override suspend fun load() = saved
    override suspend fun save(session: StoredSession) { saved = session }
    override suspend fun clear() { saved = null }
}

class SessionManagerTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `normalizes server addresses`() {
        assertEquals("https://home.example.com", SessionManager.normalizeServerUrl(" home.example.com/ "))
        assertEquals("http://10.0.2.2:8080", SessionManager.normalizeServerUrl("http://10.0.2.2:8080"))
        assertNull(SessionManager.normalizeServerUrl(""))
        assertNull(SessionManager.normalizeServerUrl("not a url"))
    }

    @Test
    fun `login stores the refresh token and signs in`() = runTest {
        val store = MemoryStore()
        val session = SessionManager(store, http)
        json("""{"accessToken":"a1","refreshToken":"r1"}""")

        assertNull(session.login(baseUrl, "me", "pw"))
        assertEquals(SessionState.LoggedIn(baseUrl, "me"), session.state.value)
        assertEquals("r1", store.saved!!.refreshToken)
        assertEquals("a1", session.accessTokenOrNull)
        assertEquals("""{"username":"me","password":"pw"}""", server.takeRequest().body!!.utf8())
    }

    @Test
    fun `wrong password is reported`() = runTest {
        val session = SessionManager(MemoryStore(), http)
        json("""{"error":"Unauthorized","message":"Invalid credentials"}""", code = 401)
        assertEquals("Wrong username or password", session.login(baseUrl, "me", "nope"))
        assertTrue(session.state.value is SessionState.Loading)
    }

    @Test
    fun `api calls refresh an expired token once and retry`() = runTest {
        val store = MemoryStore(StoredSession(baseUrl, "me", "r1"))
        val session = SessionManager(store, http).apply { restore() }
        val api = ApiClient(baseUrl, session, http).api

        json("""{"accessToken":"a2","refreshToken":"r2"}""") // refresh (no access token yet)
        json("""{"error":"Unauthorized","message":"expired"}""", code = 401) // first call
        json("""{"accessToken":"a3","refreshToken":"r3"}""") // refresh again
        json("""{"rooms":[]}""") // retried call

        assertEquals(0, api.rooms().rooms.size)
        assertEquals("/api/v1/auth/refresh", server.takeRequest().target)
        assertEquals("Bearer a2", server.takeRequest().headers["Authorization"])
        assertEquals("/api/v1/auth/refresh", server.takeRequest().target)
        assertEquals("Bearer a3", server.takeRequest().headers["Authorization"])
        assertEquals("r3", store.saved!!.refreshToken)
    }

    @Test
    fun `revoked refresh token signs out`() = runTest {
        val store = MemoryStore(StoredSession(baseUrl, "me", "r1"))
        val session = SessionManager(store, http).apply { restore() }
        json("""{"error":"Unauthorized","message":"revoked"}""", code = 401)

        assertNull(session.refreshBlocking(null))
        assertTrue(session.state.value is SessionState.LoggedOut)
        assertNull(store.saved)
    }
}
