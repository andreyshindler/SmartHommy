package com.smarthommy.app.data.session

import com.smarthommy.app.data.model.ApiError
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.TokenResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

sealed interface SessionState {
    data object Loading : SessionState
    data class LoggedOut(val message: String? = null) : SessionState
    data class LoggedIn(val serverUrl: String, val username: String) : SessionState
}

/**
 * Owns the signed-in state: a short-lived access token in memory and a rotating
 * refresh token persisted (encrypted) in [store].
 */
class SessionManager(
    private val store: SessionStore,
    private val http: OkHttpClient,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    @Volatile private var accessToken: String? = null
    @Volatile private var stored: StoredSession? = null
    private val refreshLock = Any()

    val accessTokenOrNull: String? get() = accessToken

    suspend fun restore() {
        stored = store.load()
        _state.value = stored?.let { SessionState.LoggedIn(it.serverUrl, it.username) } ?: SessionState.LoggedOut()
    }

    /** Returns null on success, or a message to show. */
    suspend fun login(serverUrlInput: String, username: String, password: String): String? {
        val serverUrl = normalizeServerUrl(serverUrlInput) ?: return "Enter the server address, e.g. https://home.example.com"
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString()
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(post("$serverUrl/api/v1/auth/login", body)).execute().use { res ->
                    val text = res.body.string()
                    if (!res.isSuccessful) return@withContext errorMessage(res.code, text)
                    val tokens = AppJson.decodeFromString<TokenResponse>(text)
                    val session = StoredSession(serverUrl, username, tokens.refreshToken)
                    store.save(session)
                    stored = session
                    accessToken = tokens.accessToken
                    _state.value = SessionState.LoggedIn(serverUrl, username)
                    null
                }
            } catch (e: IOException) {
                "Can't reach $serverUrl (${e.message ?: e.javaClass.simpleName})"
            } catch (e: Exception) {
                "That doesn't look like a SmartHommy server"
            }
        }
    }

    /**
     * Get a fresh access token. Thread-safe and blocking (called from OkHttp threads).
     * If another thread already refreshed since [staleToken] was used, returns that token.
     * Returns null, and signs out, when the refresh token is no longer valid.
     */
    fun refreshBlocking(staleToken: String?): String? = synchronized(refreshLock) {
        accessToken?.let { if (it != staleToken) return it }
        val session = stored ?: return null
        val body = buildJsonObject { put("refreshToken", session.refreshToken) }.toString()
        try {
            http.newCall(post("${session.serverUrl}/api/v1/auth/refresh", body)).execute().use { res ->
                if (res.code == 401) {
                    expire("Your session has expired. Please sign in again.")
                    return null
                }
                if (!res.isSuccessful) return null
                val tokens = AppJson.decodeFromString<TokenResponse>(res.body.string())
                val next = session.copy(refreshToken = tokens.refreshToken)
                runBlocking(Dispatchers.IO) { store.save(next) }
                stored = next
                accessToken = tokens.accessToken
                tokens.accessToken
            }
        } catch (e: IOException) {
            null // offline: keep the session, try again later
        }
    }

    suspend fun logout() {
        val session = stored
        if (session != null) {
            val body = buildJsonObject { put("refreshToken", session.refreshToken) }.toString()
            withContext(Dispatchers.IO) {
                runCatching { http.newCall(post("${session.serverUrl}/api/v1/auth/logout", body)).execute().close() }
            }
        }
        store.clear()
        stored = null
        accessToken = null
        _state.value = SessionState.LoggedOut()
    }

    private fun expire(message: String) {
        stored = null
        accessToken = null
        runBlocking(Dispatchers.IO) { store.clear() }
        _state.value = SessionState.LoggedOut(message)
    }

    private fun post(url: String, json: String) =
        Request.Builder().url(url).post(json.toRequestBody("application/json".toMediaType())).build()

    private fun errorMessage(code: Int, body: String): String {
        val msg = runCatching { AppJson.decodeFromString<ApiError>(body).message }.getOrNull().orEmpty()
        return when {
            code == 401 -> "Wrong username or password"
            code == 429 -> "Too many attempts. Wait a minute and try again."
            msg.isNotBlank() -> msg
            else -> "Server error ($code)"
        }
    }

    companion object {
        /** "home.example.com" → "https://home.example.com"; strips trailing slashes. Null if unusable. */
        fun normalizeServerUrl(input: String): String? {
            val trimmed = input.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.contains(' ')) return null
            val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
            return withScheme.takeIf { it.toHttpUrlOrNull() != null }
        }
    }
}
