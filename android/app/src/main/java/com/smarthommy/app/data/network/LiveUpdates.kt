package com.smarthommy.app.data.network

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class LiveStatus { Offline, Connecting, Live }

/**
 * Keeps the server's WebSocket (/api/v1/ws) open while the app is in the foreground,
 * reconnecting with backoff. Each (re)connect triggers [onConnected] so the caller
 * can reload state it might have missed.
 */
class LiveUpdates(
    private val http: OkHttpClient,
    private val session: SessionManager,
    private val scope: CoroutineScope,
    private val onEvent: (JsonObject) -> Unit,
    private val onConnected: () -> Unit,
) {
    private val _status = MutableStateFlow(LiveStatus.Offline)
    val status: StateFlow<LiveStatus> = _status.asStateFlow()

    private var socket: WebSocket? = null
    private var serverUrl: String? = null
    private var reconnectJob: Job? = null
    private var backoffMs = INITIAL_BACKOFF_MS
    private var generation = 0

    @Synchronized
    fun start(serverUrl: String) {
        if (this.serverUrl == serverUrl && socket != null) return
        stop()
        this.serverUrl = serverUrl
        connect()
    }

    @Synchronized
    fun stop() {
        generation++
        serverUrl = null
        reconnectJob?.cancel()
        reconnectJob = null
        socket?.close(1000, "app in background")
        socket = null
        _status.value = LiveStatus.Offline
    }

    @Synchronized
    private fun connect() {
        val url = serverUrl ?: return
        val gen = generation
        _status.value = LiveStatus.Connecting
        val token = session.accessTokenOrNull
        val request = Request.Builder().url("$url/api/v1/ws").apply {
            if (token != null) header("Authorization", "Bearer $token")
        }.build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(this@LiveUpdates) {
                    if (gen != generation) return
                    backoffMs = INITIAL_BACKOFF_MS
                    _status.value = LiveStatus.Live
                }
                onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                runCatching { AppJson.parseToJsonElement(text).jsonObject }.getOrNull()?.let(onEvent)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(gen, authFailed = false)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                retry(gen, authFailed = response?.code == 401)
        })
    }

    private fun retry(gen: Int, authFailed: Boolean) {
        synchronized(this) {
            if (gen != generation || serverUrl == null) return
            socket = null
            _status.value = LiveStatus.Connecting
            val wait = if (authFailed) 0L else backoffMs
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            reconnectJob = scope.launch(Dispatchers.IO) {
                // The access token expired: refresh it, or wait if the server can't be reached.
                if (authFailed && session.refreshBlocking(session.accessTokenOrNull) == null) delay(MAX_BACKOFF_MS)
                delay(wait)
                synchronized(this@LiveUpdates) { if (gen == generation) connect() }
            }
        }
    }

    private companion object {
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
    }
}
