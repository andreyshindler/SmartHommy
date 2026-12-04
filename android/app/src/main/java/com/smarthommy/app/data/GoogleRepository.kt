package com.smarthommy.app.data

import com.smarthommy.app.data.model.GoogleStatus
import com.smarthommy.app.data.model.GoogleVisibility
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import retrofit2.HttpException

data class GoogleState(
    val loading: Boolean = true,
    val error: String? = null,
    val status: GoogleStatus? = null,
    val syncing: Boolean = false,
)

/** Google Assistant link: status, which devices and scenes Google sees, sync and unlink. */
class GoogleRepository(private val api: () -> ApiService) {
    private val _state = MutableStateFlow(GoogleState())
    val state: StateFlow<GoogleState> = _state.asStateFlow()

    suspend fun refresh() {
        _state.update { it.copy(loading = it.status == null, error = null) }
        try {
            val status = api().google()
            _state.update { it.copy(loading = false, status = status) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    suspend fun setDeviceVisible(id: String, visible: Boolean): Failure {
        val status = _state.value.status ?: return null
        return saveVisibility(GoogleVisibility(hiddenDeviceIds = status.hiddenDeviceIds.toggled(id, hidden = !visible)))
    }

    suspend fun setSceneVisible(id: String, visible: Boolean): Failure {
        val status = _state.value.status ?: return null
        return saveVisibility(GoogleVisibility(hiddenSceneIds = status.hiddenSceneIds.toggled(id, hidden = !visible)))
    }

    /** Shows the change at once and puts it back if the server refuses it. */
    private suspend fun saveVisibility(change: GoogleVisibility): Failure {
        val before = _state.value.status ?: return null
        _state.update { it.copy(status = before.with(change)) }
        return try {
            val saved = api().updateGoogle(change)
            _state.update { s -> s.copy(status = s.status?.with(saved)) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { s ->
                s.copy(
                    status = s.status?.copy(
                        hiddenDeviceIds = if (change.hiddenDeviceIds != null) before.hiddenDeviceIds else s.status.hiddenDeviceIds,
                        hiddenSceneIds = if (change.hiddenSceneIds != null) before.hiddenSceneIds else s.status.hiddenSceneIds,
                    ),
                )
            }
            "Couldn't change what Google sees: ${e.userMessage()}"
        }
    }

    /** Asks Google to re-read the device list; returns a message either way. */
    suspend fun sync(): String {
        _state.update { it.copy(syncing = true) }
        return try {
            val response = api().syncGoogle()
            if (!response.isSuccessful) throw HttpException(response)
            "Google is updating its device list"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't sync with Google: ${e.userMessage()}"
        } finally {
            _state.update { it.copy(syncing = false) }
        }
    }

    suspend fun unlink(): String = try {
        val response = api().unlinkGoogle()
        if (!response.isSuccessful) throw HttpException(response)
        _state.update { s -> s.copy(status = s.status?.copy(linked = false, linkedAt = null, lastUsedAt = null)) }
        "Unlinked from Google"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Couldn't unlink: ${e.userMessage()}"
    }

    fun clear() {
        _state.value = GoogleState()
    }
}

private fun List<String>.toggled(id: String, hidden: Boolean): List<String> =
    if (hidden) (this + id).distinct() else this - id

private fun GoogleStatus.with(v: GoogleVisibility) = copy(
    hiddenDeviceIds = v.hiddenDeviceIds ?: hiddenDeviceIds,
    hiddenSceneIds = v.hiddenSceneIds ?: hiddenSceneIds,
)
