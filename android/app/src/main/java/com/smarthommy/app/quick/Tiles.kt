package com.smarthommy.app.quick

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.smarthommy.app.MainActivity
import com.smarthommy.app.R
import com.smarthommy.app.SmartHommyApp
import com.smarthommy.app.ui.isOn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One Quick Settings tile: shows a device's on/off state and switches it, or runs a scene. */
abstract class SlotTile(private val slot: Int) : TileService() {
    private val container get() = (application as SmartHommyApp).container
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        job?.cancel()
        job = container.scope.launch { draw() }
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    private suspend fun draw(message: String? = null) {
        val tile = qsTile ?: return
        when (val target = container.tileSlots[slot]) {
            null -> {
                tile.label = "SmartHommy"
                tile.subtitleCompat = "Tap to set up"
                tile.state = Tile.STATE_INACTIVE
                tile.icon = Icon.createWithResource(this, R.drawable.ic_notification)
            }
            is TileTarget.Device -> {
                val device = container.quick.snapshot()?.devices?.firstOrNull { it.id == target.id }
                tile.label = device?.name ?: target.name
                tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_power)
                val on = device?.isOn()
                tile.state = when {
                    device == null || !device.online -> Tile.STATE_UNAVAILABLE
                    on == true -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                tile.subtitleCompat = message ?: when {
                    device == null -> "Not found"
                    !device.online -> "Offline"
                    on == true -> "On"
                    else -> "Off"
                }
            }
            is TileTarget.Scene -> {
                tile.label = target.name.ifBlank { "Scene" }
                tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_scene)
                tile.state = Tile.STATE_INACTIVE
                tile.subtitleCompat = message ?: "Scene"
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        when (val target = container.tileSlots[slot]) {
            null -> openApp()
            is TileTarget.Device -> run {
                // Show the new state at once; the server's answer follows.
                qsTile?.let {
                    it.state = if (it.state == Tile.STATE_ACTIVE) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
                    it.subtitleCompat = "…"
                    it.updateTile()
                }
                container.scope.launch {
                    val failed = container.quick.toggle(target.id)
                    draw(failed?.let { "Failed" })
                }
            }
            is TileTarget.Scene -> run {
                qsTile?.let {
                    it.state = Tile.STATE_ACTIVE
                    it.subtitleCompat = "Running…"
                    it.updateTile()
                }
                container.scope.launch {
                    val failed = container.quick.runScene(target.id, target.name)
                    draw(if (failed == null) "Done" else "Failed")
                    delay(2_000)
                    draw()
                }
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_QUICK_CONTROLS)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

/** Subtitles exist from Android 10. */
private var Tile.subtitleCompat: CharSequence?
    get() = if (Build.VERSION.SDK_INT >= 29) subtitle else null
    set(value) {
        if (Build.VERSION.SDK_INT >= 29) subtitle = value
    }

class Tile1 : SlotTile(1)
class Tile2 : SlotTile(2)
class Tile3 : SlotTile(3)
