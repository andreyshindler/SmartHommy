package com.smarthommy.app.quick

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import androidx.glance.appwidget.updateAll
import com.smarthommy.app.AppContainer
import com.smarthommy.app.data.Failure
import com.smarthommy.app.data.HomeSnapshot
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.network.userMessage
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.ui.canToggle
import com.smarthommy.app.ui.toggleCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Device switches and scenes for the home-screen widget and the Quick Settings tiles,
 * which work without the app's screens open (often with the app not even running).
 */
class QuickControls(private val context: Context, private val container: AppContainer) {
    /** The home to draw: the app's own if it's current, otherwise the copy saved on the phone. */
    suspend fun snapshot(): HomeSnapshot? {
        val s = container.home.state.value
        if (s.devices.isNotEmpty() && !s.fromCache && s.error == null && s.asOf != null) {
            return HomeSnapshot(s.asOf, s.rooms, s.devices, s.integrations)
        }
        return container.homeCache.read()
    }

    private suspend fun signedIn(): Boolean {
        // Started cold for a tap: wait for the saved session.
        val session = withTimeoutOrNull(5_000) { container.session.state.first { it !is SessionState.Loading } }
        return session is SessionState.LoggedIn
    }

    /** Fresh states from the server, saved for the widget and tiles. */
    suspend fun refresh(): Failure {
        if (!signedIn()) return SIGN_IN
        container.home.refresh()
        container.home.save(live = true)
        return container.home.state.value.error
    }

    /** Switches a device on or off (a heater: off or heating). */
    suspend fun toggle(deviceId: String): Failure {
        if (!signedIn()) return SIGN_IN
        val home = container.home
        if (home.state.value.device(deviceId) == null || home.state.value.fromCache) home.refresh()
        val device = home.state.value.device(deviceId) ?: return home.state.value.error ?: "That device is gone"
        if (!device.canToggle()) return "${device.name} can't be switched on and off"
        val failed = home.send(deviceId, device.toggleCommand())
        // Saving also redraws the widget and tiles with the server's answer.
        home.save(live = true)
        return failed
    }

    suspend fun runScene(sceneId: String, name: String): Failure {
        if (!signedIn()) return SIGN_IN
        return try {
            val result = container.api().runScene(sceneId)
            val failed = result.results.count { !it.ok }
            if (failed == 0) null else "$name: $failed step${if (failed == 1) "" else "s"} failed"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "$name: ${e.userMessage()}"
        }
    }

    /** Redraws the widget and asks the system to refresh the tiles; called whenever the saved home changes. */
    suspend fun redraw() {
        runCatching { HomeWidget().updateAll(context) }
        for (tile in TileSlots.services) {
            runCatching { TileService.requestListeningState(context, ComponentName(context, tile)) }
        }
    }

    companion object {
        const val SIGN_IN = "Open SmartHommy and sign in first"
    }
}

/** The devices the widget shows: favourites, or else every device that switches on and off. */
fun widgetDevices(devices: List<Device>, max: Int = 6): List<Device> {
    val favourites = devices.filter { it.favourite }
    return (favourites.ifEmpty { devices.filter { it.canToggle() } }).take(max)
}
