package com.smarthommy.app

import android.content.Context
import com.smarthommy.app.data.AutomationsRepository
import com.smarthommy.app.data.GoogleRepository
import com.smarthommy.app.data.FileHomeCache
import com.smarthommy.app.data.PresenceRepository
import com.smarthommy.app.data.PushRepository
import com.smarthommy.app.presence.GeofencePresence
import com.smarthommy.app.quick.QuickControls
import com.smarthommy.app.quick.TileSlots
import com.smarthommy.app.push.FirebasePush
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.IntegrationsRepository
import com.smarthommy.app.data.network.ApiClient
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.LiveUpdates
import com.smarthommy.app.data.session.DataStoreSessionStore
import com.smarthommy.app.data.session.SessionManager
import com.smarthommy.app.data.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency wiring; one instance per process. */
class AppContainer(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val baseHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    val sessionStore = DataStoreSessionStore(context)
    val session = SessionManager(sessionStore, baseHttp)

    @Volatile private var client: ApiClient? = null

    /** The API for the signed-in server. */
    fun api(): ApiService {
        val state = session.state.value as? SessionState.LoggedIn ?: error("Not signed in")
        val current = client
        if (current != null && current.serverUrl == state.serverUrl) return current.api
        return synchronized(this) {
            client?.takeIf { it.serverUrl == state.serverUrl }?.api
                ?: ApiClient(state.serverUrl, session, baseHttp).also { client = it }.api
        }
    }

    /** The home last seen, so the app (and its widgets) open with something to show, also offline. */
    val homeCache = FileHomeCache(java.io.File(context.filesDir, "home.json")) { quick.redraw() }
    val quick = QuickControls(context, this)
    val tileSlots = TileSlots(context)
    val home = HomeRepository(::api, homeCache)
    val integrations = IntegrationsRepository(::api, home)
    val automations = AutomationsRepository(::api)
    val google = GoogleRepository(::api)
    val firebase = FirebasePush(context)
    val push = PushRepository(::api, firebase)
    val geofence = GeofencePresence(context)
    val presence = PresenceRepository(::api, geofence)

    val live: LiveUpdates by lazy {
        LiveUpdates(
            http = baseHttp,
            session = session,
            scope = scope,
            onEvent = { event ->
                home.handleEvent(event)
                // The next run time moves on after a run: re-read it.
                automations.handleEvent(event)?.let { id -> scope.launch { automations.refreshAutomation(id) } }
                // Someone got home or left: re-read who's home (only if the screen has loaded it).
                if (event["type"]?.jsonPrimitive?.content == "presence.changed" && presence.state.value.status != null) {
                    scope.launch { presence.load() }
                }
                if (event["type"]?.jsonPrimitive?.content == "integration.status") {
                    val id = event["integrationId"]?.jsonPrimitive?.content
                    val status = event["status"]?.jsonPrimitive?.content
                    if (id != null && status != null) {
                        integrations.onStatus(id, status, event["error"]?.jsonPrimitive?.contentOrNull)
                    }
                }
            },
            onConnected = {
                scope.launch {
                    home.refresh()
                    if (automations.state.value.loaded) automations.refresh()
                }
            },
        )
    }
}
