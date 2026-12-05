package com.smarthommy.app.ui.quick

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.R
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.quick.HomeWidgetReceiver
import com.smarthommy.app.quick.TileSlots
import com.smarthommy.app.quick.TileTarget
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.canToggle
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun QuickControlsRoute(onBack: () -> Unit, onMessage: suspend (String) -> Unit) {
    val container = appContainer()
    val home by container.home.state.collectAsStateWithLifecycle()
    val automations by container.automations.state.collectAsStateWithLifecycle()
    var slots by remember { mutableStateOf(container.tileSlots.all()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        if (!automations.loaded) launch { container.automations.refresh() }
        if (home.devices.isEmpty()) launch { container.home.refresh() }
    }
    val widgets = remember { context.getSystemService(AppWidgetManager::class.java) }
    QuickControlsScreen(
        slots = slots,
        devices = home.devices.filter { it.canToggle() },
        scenes = automations.scenes,
        canAddTile = Build.VERSION.SDK_INT >= 33,
        canPinWidget = widgets?.isRequestPinAppWidgetSupported == true,
        onBack = onBack,
        onSet = { slot, target ->
            container.tileSlots[slot] = target
            slots = container.tileSlots.all()
            scope.launch { container.quick.redraw() }
        },
        onAddTile = { slot ->
            if (Build.VERSION.SDK_INT >= 33) {
                val name = slots[slot - 1]?.name?.ifBlank { null } ?: "SmartHommy $slot"
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, TileSlots.services[slot - 1]),
                    name,
                    Icon.createWithResource(context, if (slots[slot - 1] is TileTarget.Scene) R.drawable.ic_tile_scene else R.drawable.ic_tile_power),
                    ContextCompat.getMainExecutor(context),
                ) { result ->
                    if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        scope.launch { onMessage("That tile is already in Quick Settings") }
                    }
                }
            }
        },
        onPinWidget = { widgets?.requestPinAppWidget(ComponentName(context, HomeWidgetReceiver::class.java), null, null) },
    )
    // Keep the tiles in step if a device or scene was renamed.
    LaunchedEffect(home.devices, automations.scenes) {
        slots.forEachIndexed { i, target ->
            val name = when (target) {
                is TileTarget.Device -> home.devices.firstOrNull { it.id == target.id }?.name
                is TileTarget.Scene -> automations.scenes.firstOrNull { it.id == target.id }?.name
                null -> null
            }
            if (target != null && name != null && name != target.name) {
                container.tileSlots[i + 1] = when (target) {
                    is TileTarget.Device -> target.copy(name = name)
                    is TileTarget.Scene -> target.copy(name = name)
                }
            }
        }
        slots = container.tileSlots.all()
        TileSlots.services.forEach { runCatching { TileService.requestListeningState(context, ComponentName(context, it)) } }
    }
}

/** What a tile row shows. */
fun TileTarget?.describe(): String = when (this) {
    null -> "Not set"
    is TileTarget.Device -> name.ifBlank { "A device" }
    is TileTarget.Scene -> "Run “${name.ifBlank { "a scene" }}”"
}

@Composable
fun QuickControlsScreen(
    slots: List<TileTarget?>,
    devices: List<Device>,
    scenes: List<Scene>,
    canAddTile: Boolean,
    canPinWidget: Boolean,
    onBack: () -> Unit,
    onSet: (Int, TileTarget?) -> Unit,
    onAddTile: (Int) -> Unit,
    onPinWidget: () -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Text("Quick controls", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
        }

        SectionLabel("Quick Settings tiles")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, end = 8.dp)) {
                slots.forEachIndexed { i, target ->
                    if (i > 0) HorizontalDivider(color = Palette.Border, modifier = Modifier.padding(end = 8.dp))
                    val slot = i + 1
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .clickable(role = Role.Button, onClickLabel = "Choose what tile $slot does") { picking = slot },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val icon = when (target) {
                            is TileTarget.Scene -> AppIcons.Play
                            else -> AppIcons.Power
                        }
                        Icon(icon, contentDescription = null, tint = if (target == null) Palette.Muted else Palette.Amber, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f).padding(start = 14.dp, top = 8.dp, bottom = 8.dp)) {
                            Text("SmartHommy $slot", style = MaterialTheme.typography.bodyLarge)
                            Text(target.describe(), style = MaterialTheme.typography.bodySmall, color = if (target == null) Palette.Muted else Palette.Amber)
                        }
                        if (canAddTile && target != null) {
                            TextButton(onClick = { onAddTile(slot) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add", color = Palette.Amber) }
                        }
                    }
                }
            }
        }
        Text(
            if (canAddTile) {
                "Tap a tile to choose a device to switch or a scene to run, then Add it. " +
                    "You can also pull down Quick Settings, tap the pencil and drag SmartHommy 1–3 in."
            } else {
                "Tap a tile to choose a device to switch or a scene to run. Then pull down Quick Settings, tap the pencil and drag SmartHommy 1–3 in."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Muted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        SectionLabel("Home-screen widget", Modifier.padding(top = 12.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Shows up to six favourite devices with their state; a tap switches one. Star a device on its page to put it there " +
                        "(with no favourites, it shows the first devices that switch on and off). It refreshes every 30 minutes, " +
                        "when you open the app, and with its refresh button.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (canPinWidget) {
                    OutlinedButton(onClick = onPinWidget, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Add to home screen") }
                } else {
                    Text("Long-press your home screen, choose Widgets, then SmartHommy.", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                }
            }
        }
    }
    picking?.let { slot ->
        TargetPicker(
            current = slots.getOrNull(slot - 1),
            devices = devices,
            scenes = scenes,
            onPick = { onSet(slot, it); picking = null },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun TargetPicker(current: TileTarget?, devices: List<Device>, scenes: List<Scene>, onPick: (TileTarget?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tile does") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (devices.isNotEmpty()) item { SectionLabel("Switch a device", Modifier.padding(vertical = 8.dp)) }
                items(devices, key = { "d" + it.id }) { d ->
                    PickRow(AppIcons.forKind(d.kind), d.name, current is TileTarget.Device && current.id == d.id) {
                        onPick(TileTarget.Device(d.id, d.name))
                    }
                }
                if (scenes.isNotEmpty()) item { SectionLabel("Run a scene", Modifier.padding(top = 16.dp, bottom = 8.dp)) }
                items(scenes, key = { "s" + it.id }) { s ->
                    PickRow(AppIcons.forScene(s.icon), s.name, current is TileTarget.Scene && current.id == s.id) {
                        onPick(TileTarget.Scene(s.id, s.name))
                    }
                }
                if (devices.isEmpty() && scenes.isEmpty()) item { Text("No devices or scenes yet.", color = Palette.Muted) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        dismissButton = if (current != null) {
            { TextButton(onClick = { onPick(null) }) { Text("Clear", color = Palette.Coral) } }
        } else {
            null
        },
    )
}

@Composable
private fun PickRow(icon: ImageVector, name: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) Palette.Amber else Palette.TextSoft, modifier = Modifier.size(20.dp))
        Text(name, color = if (selected) Palette.Amber else Palette.Text, modifier = Modifier.weight(1f).padding(start = 14.dp))
        if (selected) Icon(AppIcons.Check, contentDescription = "Chosen", tint = Palette.Amber, modifier = Modifier.size(18.dp))
    }
}
