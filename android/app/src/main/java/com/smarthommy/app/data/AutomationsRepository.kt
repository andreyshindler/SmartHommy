package com.smarthommy.app.data

import com.smarthommy.app.data.model.Automation
import com.smarthommy.app.data.model.AutomationInput
import com.smarthommy.app.data.model.AutomationRun
import com.smarthommy.app.data.model.HomeSettings
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.data.model.SceneInput
import com.smarthommy.app.data.network.ApiService
import com.smarthommy.app.data.network.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class AutomationsState(
    val loading: Boolean = true,
    val loaded: Boolean = false,
    val error: String? = null,
    val automations: List<Automation> = emptyList(),
    val scenes: List<Scene> = emptyList(),
    val settings: HomeSettings? = null,
    /** Scene and automation ids being run right now. */
    val running: Set<String> = emptySet(),
) {
    fun scene(id: String): Scene? = scenes.firstOrNull { it.id == id }
    fun automation(id: String): Automation? = automations.firstOrNull { it.id == id }
}

/** Outcome of an action, for a snackbar: null on success. */
typealias Failure = String?

class AutomationsRepository(private val api: () -> ApiService) {
    private val _state = MutableStateFlow(AutomationsState())
    val state: StateFlow<AutomationsState> = _state.asStateFlow()

    suspend fun refresh() {
        _state.update { it.copy(loading = !it.loaded, error = null) }
        try {
            val automations = api().automations().automations
            val scenes = api().scenes().scenes
            val settings = api().settings()
            _state.update {
                it.copy(loading = false, loaded = true, automations = automations, scenes = scenes, settings = settings)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.userMessage()) }
        }
    }

    /** Re-reads one automation, e.g. for its next run time after it ran. */
    suspend fun refreshAutomation(id: String) {
        runCatching { api().automation(id) }.onSuccess(::upsert)
    }

    /** Returns a short message saying how it went. */
    suspend fun runScene(id: String): String {
        val name = _state.value.scene(id)?.name ?: "Scene"
        return running(id) {
            val result = api().runScene(id)
            val failed = result.results.count { !it.ok }
            when {
                failed == 0 -> "$name is on"
                failed == result.results.size -> "$name didn't run: ${result.results.first().error ?: "devices didn't respond"}"
                else -> "$name ran, but $failed of ${result.results.size} devices didn't respond"
            }
        }
    }

    suspend fun runAutomation(id: String): String {
        val name = _state.value.automation(id)?.name ?: "Automation"
        return running(id) {
            val run = api().runAutomation(id)
            refreshAutomation(id)
            if (run.ok) "$name ran" else "$name ran with problems: ${run.error ?: "a step failed"}"
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean): Failure {
        val before = _state.value.automation(id) ?: return null
        upsert(before.copy(enabled = enabled))
        return attempt { upsert(api().patchAutomation(id, buildJsonObject { put("enabled", enabled) })) }
            ?.also { upsert(before) }
    }

    /** Creates when [id] is null. Returns the saved scene, or throws with the server's message. */
    suspend fun saveScene(id: String?, input: SceneInput): Scene {
        val scene = id?.let { api().updateScene(it, input) } ?: api().createScene(input)
        _state.update { s -> s.copy(scenes = (s.scenes.filterNot { it.id == scene.id } + scene).sortedWith(sceneOrder)) }
        // Automations that run this scene may have lost or gained a problem.
        if (id != null) refreshAutomations()
        return scene
    }

    suspend fun deleteScene(id: String): Failure = attempt {
        val res = api().deleteScene(id)
        if (!res.isSuccessful) throw retrofit2.HttpException(res)
        _state.update { s -> s.copy(scenes = s.scenes.filterNot { it.id == id }) }
    }

    suspend fun saveAutomation(id: String?, input: AutomationInput): Automation {
        val automation = id?.let { api().updateAutomation(it, input) } ?: api().createAutomation(input)
        upsert(automation)
        return automation
    }

    suspend fun deleteAutomation(id: String): Failure = attempt {
        val res = api().deleteAutomation(id)
        if (!res.isSuccessful) throw retrofit2.HttpException(res)
        _state.update { s -> s.copy(automations = s.automations.filterNot { it.id == id }) }
    }

    suspend fun runs(id: String): List<AutomationRun> = api().automationRuns(id).runs

    suspend fun setTimeZone(timeZone: String): Failure = updateSettings(buildJsonObject { put("timeZone", timeZone) })

    /** Null clears the location (sunrise and sunset automations then stop). */
    suspend fun setLocation(latitude: Double?, longitude: Double?): Failure = updateSettings(
        buildJsonObject {
            if (latitude == null || longitude == null) {
                put("latitude", JsonNull)
                put("longitude", JsonNull)
            } else {
                put("latitude", latitude)
                put("longitude", longitude)
            }
        },
    )

    private suspend fun updateSettings(body: JsonObject): Failure = attempt {
        _state.update { it.copy(settings = api().updateSettings(body)) }
        // Sun automations' next run and problems depend on these.
        refreshAutomations()
    }

    /** Live `automation.ran` events. */
    fun handleEvent(event: JsonObject): String? {
        if (event["type"]?.jsonPrimitive?.content != "automation.ran") return null
        val id = event["automationId"]?.jsonPrimitive?.content ?: return null
        val ok = event["ok"]?.jsonPrimitive?.booleanOrNull ?: true
        _state.update { s ->
            s.copy(
                automations = s.automations.map {
                    if (it.id != id) it
                    else it.copy(
                        lastRunAt = event["at"]?.jsonPrimitive?.contentOrNull ?: it.lastRunAt,
                        lastStatus = if (ok) "ok" else "error",
                        lastError = event["error"]?.takeUnless { e -> e is JsonNull }?.jsonPrimitive?.contentOrNull,
                    )
                },
            )
        }
        return id
    }

    fun clear() {
        _state.value = AutomationsState()
    }

    private suspend fun refreshAutomations() {
        runCatching { api().automations().automations }.onSuccess { list -> _state.update { it.copy(automations = list) } }
    }

    private fun upsert(a: Automation) = _state.update { s ->
        val exists = s.automations.any { it.id == a.id }
        s.copy(automations = if (exists) s.automations.map { if (it.id == a.id) a else it } else s.automations + a)
    }

    private suspend fun running(id: String, block: suspend () -> String): String {
        _state.update { it.copy(running = it.running + id) }
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.userMessage()
        } finally {
            _state.update { it.copy(running = it.running - id) }
        }
    }

    private suspend fun attempt(block: suspend () -> Unit): Failure = try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.userMessage()
    }

    private companion object {
        val sceneOrder = compareBy<Scene>({ it.sortOrder }, { it.name.lowercase() })
    }
}
