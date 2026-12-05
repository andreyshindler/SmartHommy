package com.smarthommy.app.data

import com.smarthommy.app.data.model.FirebaseSettings
import com.smarthommy.app.data.model.PushRegistration
import com.smarthommy.app.data.model.PushStatus
import com.smarthommy.app.data.model.PushToken
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import retrofit2.HttpException

/** What push needs from the phone; Firebase in the app, a fake in tests. */
interface PushPlatform {
    /** The user allows notifications from SmartHommy (always true before Android 13 unless turned off). */
    fun notificationsAllowed(): Boolean

    /** Starts Firebase with the server's settings if it isn't already, and returns this phone's token. */
    suspend fun token(settings: FirebaseSettings): String

    suspend fun deleteToken()

    val deviceName: String
}

data class PushState(
    val loading: Boolean = true,
    val error: String? = null,
    val status: PushStatus? = null,
    /** Notifications are allowed on this phone. */
    val allowed: Boolean = false,
    /** This phone's id on the server once it's registered. */
    val thisPhoneId: String? = null,
    val testing: Boolean = false,
) {
    /** On for this phone: set up on the server, allowed here and registered. */
    val on: Boolean get() = status?.configured == true && allowed && thisPhoneId != null
}

class PushRepository(private val api: () -> ApiService, private val platform: PushPlatform) {
    private val _state = MutableStateFlow(PushState())
    val state: StateFlow<PushState> = _state.asStateFlow()
    private var token: String? = null

    /** Reads the server's push setup and, if notifications are allowed, registers this phone. Safe to call often. */
    suspend fun refresh() {
        _state.update { it.copy(loading = it.status == null, error = null, allowed = platform.notificationsAllowed()) }
        try {
            val status = api().push()
            _state.update { it.copy(loading = false, status = status) }
            if (status.configured && status.firebase != null && platform.notificationsAllowed()) register(status.firebase)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    private suspend fun register(settings: FirebaseSettings) {
        val token = platform.token(settings)
        val phone = api().registerPush(PushRegistration(token, platform.deviceName))
        this.token = token
        _state.update { s ->
            val devices = s.status?.devices.orEmpty().filterNot { it.id == phone.id } + phone
            s.copy(thisPhoneId = phone.id, status = s.status?.copy(devices = devices.sortedBy { it.createdAt }))
        }
    }

    /** Firebase gave this phone a new token. */
    suspend fun onNewToken(token: String) {
        if (token == this.token || !platform.notificationsAllowed()) return
        val status = _state.value.status ?: return
        if (!status.configured) return
        runCatching { api().registerPush(PushRegistration(token, platform.deviceName)) }
            .onSuccess { phone -> this.token = token; _state.update { it.copy(thisPhoneId = phone.id) } }
    }

    /** After the permission prompt, or coming back from the system settings. */
    suspend fun permissionChanged() {
        val allowed = platform.notificationsAllowed()
        if (allowed == _state.value.allowed && (!allowed || _state.value.thisPhoneId != null)) return
        if (allowed) {
            refresh()
        } else {
            // Turned off in the system settings: stop the server sending to this phone.
            unregisterThisPhone()
            _state.update { it.copy(allowed = false) }
        }
    }

    suspend fun sendTest(): String {
        _state.update { it.copy(testing = true) }
        return try {
            val result = api().testPush()
            if (result.sent == 1) "Sent to 1 phone" else "Sent to ${result.sent} phones"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't send: ${e.userMessage()}"
        } finally {
            _state.update { it.copy(testing = false) }
        }
    }

    /** Stops notifications to another phone (e.g. an old one). */
    suspend fun remove(id: String): Failure = try {
        val response = api().removePushDevice(id)
        if (!response.isSuccessful && response.code() != 404) throw HttpException(response)
        _state.update { s ->
            s.copy(
                status = s.status?.copy(devices = s.status.devices.filterNot { it.id == id }),
                thisPhoneId = s.thisPhoneId.takeUnless { it == id },
            )
        }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Couldn't remove the phone: ${e.userMessage()}"
    }

    /** Before signing out: this phone stops getting this home's notifications. Best effort. */
    suspend fun unregisterThisPhone() {
        val token = token ?: return
        runCatching { api().unregisterPush(PushToken(token)) }
        runCatching { platform.deleteToken() }
        this.token = null
        _state.update { s ->
            val id = s.thisPhoneId
            s.copy(thisPhoneId = null, status = s.status?.copy(devices = s.status.devices.filterNot { it.id == id }))
        }
    }

    fun clear() {
        token = null
        _state.value = PushState()
    }
}
