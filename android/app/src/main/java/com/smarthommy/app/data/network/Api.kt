package com.smarthommy.app.data.network

import com.smarthommy.app.data.model.AnnounceRequest
import com.smarthommy.app.data.model.ApiError
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.Automation
import com.smarthommy.app.data.model.AutomationInput
import com.smarthommy.app.data.model.AutomationRun
import com.smarthommy.app.data.model.AutomationRunsResponse
import com.smarthommy.app.data.model.AutomationsResponse
import com.smarthommy.app.data.model.AvailableIntegrationsResponse
import com.smarthommy.app.data.model.GoogleStatus
import com.smarthommy.app.data.model.GoogleVisibility
import com.smarthommy.app.data.model.HomeSettings
import com.smarthommy.app.data.model.PresenceReport
import com.smarthommy.app.data.model.PresenceStatus
import com.smarthommy.app.data.model.PushDevice
import com.smarthommy.app.data.model.PushRegistration
import com.smarthommy.app.data.model.PushStatus
import com.smarthommy.app.data.model.PushTestResult
import com.smarthommy.app.data.model.PushToken
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.data.model.SceneInput
import com.smarthommy.app.data.model.SceneRunResult
import com.smarthommy.app.data.model.ScenesResponse
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.HomeResponse
import com.smarthommy.app.data.model.IntegrationInfo
import com.smarthommy.app.data.model.IntegrationsResponse
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.model.RoomsResponse
import com.smarthommy.app.data.session.SessionManager
import kotlinx.serialization.json.JsonObject
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import java.io.IOException

/** SmartHommy REST API v1 (see backend/README.md). */
interface ApiService {
    @GET("home") suspend fun home(): HomeResponse

    @GET("devices/{id}") suspend fun device(@Path("id") id: String): Device

    @POST("devices/{id}/commands") suspend fun command(@Path("id") id: String, @Body body: JsonObject): Device

    @POST("devices/announce") suspend fun announce(@Body body: AnnounceRequest): retrofit2.Response<Unit>

    @PATCH("devices/{id}") suspend fun updateDevice(@Path("id") id: String, @Body body: JsonObject): Device

    @GET("rooms") suspend fun rooms(): RoomsResponse

    @POST("rooms") suspend fun createRoom(@Body body: JsonObject): Room

    @PATCH("rooms/{id}") suspend fun updateRoom(@Path("id") id: String, @Body body: JsonObject): Room

    /** Every room's id, in the new order. */
    @PUT("rooms/order") suspend fun reorderRooms(@Body body: JsonObject): RoomsResponse

    @DELETE("rooms/{id}") suspend fun deleteRoom(@Path("id") id: String): retrofit2.Response<Unit>

    @GET("integrations") suspend fun integrations(): IntegrationsResponse

    @GET("integrations/available") suspend fun availableIntegrations(): AvailableIntegrationsResponse

    @POST("integrations/{id}/connect") suspend fun connect(@Path("id") id: String, @Body config: JsonObject): IntegrationInfo

    @POST("integrations/{id}/sync") suspend fun sync(@Path("id") id: String): IntegrationInfo

    @DELETE("integrations/{id}") suspend fun disconnect(@Path("id") id: String): retrofit2.Response<Unit>

    @GET("scenes") suspend fun scenes(): ScenesResponse

    @POST("scenes") suspend fun createScene(@Body body: SceneInput): Scene

    @PATCH("scenes/{id}") suspend fun updateScene(@Path("id") id: String, @Body body: SceneInput): Scene

    @DELETE("scenes/{id}") suspend fun deleteScene(@Path("id") id: String): retrofit2.Response<Unit>

    @POST("scenes/{id}/run") suspend fun runScene(@Path("id") id: String): SceneRunResult

    @GET("automations") suspend fun automations(): AutomationsResponse

    @GET("automations/{id}") suspend fun automation(@Path("id") id: String): Automation

    @POST("automations") suspend fun createAutomation(@Body body: AutomationInput): Automation

    @PATCH("automations/{id}") suspend fun updateAutomation(@Path("id") id: String, @Body body: AutomationInput): Automation

    /** Partial update, e.g. `{"enabled": false}`. */
    @PATCH("automations/{id}") suspend fun patchAutomation(@Path("id") id: String, @Body body: JsonObject): Automation

    @DELETE("automations/{id}") suspend fun deleteAutomation(@Path("id") id: String): retrofit2.Response<Unit>

    @POST("automations/{id}/run") suspend fun runAutomation(@Path("id") id: String): AutomationRun

    @GET("automations/{id}/runs") suspend fun automationRuns(@Path("id") id: String): AutomationRunsResponse

    @GET("settings") suspend fun settings(): HomeSettings

    @PATCH("settings") suspend fun updateSettings(@Body body: JsonObject): HomeSettings

    @GET("google") suspend fun google(): GoogleStatus

    /** Returns only the visibility lists; merge them into the status. */
    @PATCH("google") suspend fun updateGoogle(@Body body: GoogleVisibility): GoogleVisibility

    @POST("google/sync") suspend fun syncGoogle(): retrofit2.Response<Unit>

    @DELETE("google/link") suspend fun unlinkGoogle(): retrofit2.Response<Unit>

    @GET("push") suspend fun push(): PushStatus

    @POST("push/devices") suspend fun registerPush(@Body body: PushRegistration): PushDevice

    @POST("push/devices/unregister") suspend fun unregisterPush(@Body body: PushToken): retrofit2.Response<Unit>

    @DELETE("push/devices/{id}") suspend fun removePushDevice(@Path("id") id: String): retrofit2.Response<Unit>

    @POST("push/test") suspend fun testPush(): PushTestResult

    @GET("presence") suspend fun presence(): PresenceStatus

    @PUT("presence/phones/{id}") suspend fun reportPresence(@Path("id") id: String, @Body body: PresenceReport): PresenceStatus

    @DELETE("presence/phones/{id}") suspend fun removePresencePhone(@Path("id") id: String): PresenceStatus
}

/** Authenticated HTTP client + Retrofit service for one server. */
class ApiClient(val serverUrl: String, session: SessionManager, baseHttp: OkHttpClient) {
    val http: OkHttpClient = baseHttp.newBuilder()
        .addInterceptor(BearerInterceptor(session))
        .authenticator(RefreshingAuthenticator(session))
        .build()

    val api: ApiService = Retrofit.Builder()
        .baseUrl("$serverUrl/api/v1/")
        .client(http)
        .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ApiService::class.java)
}

private class BearerInterceptor(private val session: SessionManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = session.accessTokenOrNull ?: session.refreshBlocking(null)
        val request = if (token != null) chain.request().withBearer(token) else chain.request()
        return chain.proceed(request)
    }
}

/** On 401, refresh the access token once and retry; gives up (signing out) if refresh fails. */
private class RefreshingAuthenticator(private val session: SessionManager) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.priorResponse != null) return null
        val used = response.request.header("Authorization")?.removePrefix("Bearer ")
        val fresh = session.refreshBlocking(used) ?: return null
        return response.request.withBearer(fresh)
    }
}

internal fun Request.withBearer(token: String): Request =
    newBuilder().header("Authorization", "Bearer $token").build()

/** A short, human-readable message for any API failure. */
fun Throwable.userMessage(): String = when (this) {
    is HttpException -> {
        val body = response()?.errorBody()?.string().orEmpty()
        runCatching { AppJson.decodeFromString<ApiError>(body).message }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "Server error (${code()})"
    }
    is IOException -> "Can't reach your SmartHommy server"
    else -> message ?: "Something went wrong"
}
