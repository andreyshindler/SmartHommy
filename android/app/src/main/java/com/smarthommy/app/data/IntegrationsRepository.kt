package com.smarthommy.app.data

import com.smarthommy.app.data.model.AvailableIntegration
import com.smarthommy.app.data.model.IntegrationInfo
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject

data class IntegrationsState(
    val loading: Boolean = true,
    val error: String? = null,
    val connected: List<IntegrationInfo> = emptyList(),
    val available: List<AvailableIntegration> = emptyList(),
    /** Integration ids with a sync or disconnect in flight. */
    val busy: Set<String> = emptySet(),
)

class IntegrationsRepository(private val api: () -> ApiService, private val home: HomeRepository) {
    private val _state = MutableStateFlow(IntegrationsState())
    val state: StateFlow<IntegrationsState> = _state.asStateFlow()

    suspend fun refresh() {
        _state.update { it.copy(loading = it.connected.isEmpty() && it.available.isEmpty(), error = null) }
        try {
            val connected = api().integrations().integrations
            val available = api().availableIntegrations().integrations
            _state.update { it.copy(loading = false, connected = connected, available = available) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    /** Returns null on success, or the server's message. */
    suspend fun connect(id: String, config: JsonObject): String? = try {
        val info = api().connect(id, config)
        upsert(info)
        home.refresh()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.userMessage()
    }

    suspend fun sync(id: String): String? = busy(id) {
        upsert(api().sync(id))
        home.refresh()
    }

    suspend fun disconnect(id: String): String? = busy(id) {
        val res = api().disconnect(id)
        if (!res.isSuccessful) throw retrofit2.HttpException(res)
        _state.update { s -> s.copy(connected = s.connected.filterNot { it.id == id }) }
        home.refresh()
    }

    /** Live `integration.status` events. */
    fun onStatus(id: String, status: String, error: String?) {
        _state.update { s -> s.copy(connected = s.connected.map { if (it.id == id) it.copy(status = status, error = error) else it }) }
    }

    fun clear() {
        _state.value = IntegrationsState()
    }

    private fun upsert(info: IntegrationInfo) = _state.update { s ->
        val others = s.connected.filterNot { it.id == info.id }
        s.copy(connected = (others + info).sortedBy { it.id })
    }

    private suspend fun busy(id: String, block: suspend () -> Unit): String? {
        _state.update { it.copy(busy = it.busy + id) }
        return try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.userMessage()
        } finally {
            _state.update { it.copy(busy = it.busy - id) }
        }
    }
}
