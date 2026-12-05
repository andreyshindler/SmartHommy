package com.smarthommy.app.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.ColorRgb
import com.smarthommy.app.data.model.ColorTemperature
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Lock
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.model.OpenClose
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.display
import com.smarthommy.app.ui.home.integrationLabel
import com.smarthommy.app.ui.sensorLabel
import com.smarthommy.app.ui.statusLine
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DeviceViewModel(private val home: HomeRepository, val deviceId: String) : ViewModel() {
    val device = home.state.map { it.device(deviceId) }.stateIn(viewModelScope, SharingStarted.Eagerly, home.state.value.device(deviceId))
    val rooms = home.state.map { it.rooms }.stateIn(viewModelScope, SharingStarted.Eagerly, home.state.value.rooms)

    private val _announce = MutableStateFlow(AnnounceState())
    val announce = _announce.asStateFlow()

    fun send(cmd: Command) = viewModelScope.launch { home.send(deviceId, cmd) }
    fun announce(message: String) {
        val text = message.trim()
        if (text.isEmpty() || _announce.value.sending) return
        _announce.value = AnnounceState(sending = true)
        viewModelScope.launch {
            val failure = home.announce(listOf(deviceId), text)
            _announce.value = if (failure == null) AnnounceState(sent = text) else AnnounceState(error = failure)
        }
    }
    fun rename(name: String?) = viewModelScope.launch { home.rename(deviceId, name) }
    fun moveTo(roomId: String?) = viewModelScope.launch { home.moveToRoom(deviceId, roomId) }
    fun favourite(value: Boolean) = viewModelScope.launch { home.setFavourite(deviceId, value) }
    fun createRoomAndMove(name: String) = viewModelScope.launch {
        home.createRoom(name)?.let { home.moveToRoom(deviceId, it.id) }
    }
}

@Composable
fun DeviceRoute(deviceId: String, onBack: () -> Unit) {
    val vm = containerViewModel(key = "device-$deviceId") { DeviceViewModel(it.home, deviceId) }
    val device by vm.device.collectAsStateWithLifecycle()
    val rooms by vm.rooms.collectAsStateWithLifecycle()
    val announce by vm.announce.collectAsStateWithLifecycle()
    val d = device
    if (d == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("This device is no longer available.", color = Palette.Muted)
        }
        return
    }
    DeviceScreen(
        device = d,
        rooms = rooms,
        onBack = onBack,
        onCommand = vm::send,
        onRename = vm::rename,
        onMove = vm::moveTo,
        onCreateRoom = vm::createRoomAndMove,
        onFavourite = vm::favourite,
        announce = announce,
        onAnnounce = vm::announce,
    )
}

@Composable
fun DeviceScreen(
    device: Device,
    rooms: List<Room>,
    onBack: () -> Unit,
    onCommand: (Command) -> Unit,
    onRename: (String?) -> Unit,
    onMove: (String?) -> Unit,
    onCreateRoom: (String) -> Unit,
    onFavourite: (Boolean) -> Unit,
    announce: AnnounceState = AnnounceState(),
    onAnnounce: (String) -> Unit = {},
) {
    val accent = when {
        device.cap<Thermostat>() != null -> Palette.Blue
        device.isSpeaker -> Palette.Teal
        else -> Palette.Amber
    }
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var choosingRoom by remember { mutableStateOf(false) }
    val roomName = rooms.firstOrNull { it.id == device.roomId }?.name

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(device.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
                Text(
                    listOfNotNull(roomName, "via ${integrationLabel(device.integrationId)}").joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Muted,
                )
            }
            Box {
                SquareIconButton(AppIcons.More, "Device options", { menuOpen = true })
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menuOpen = false; renaming = true })
                    DropdownMenuItem(text = { Text("Choose room") }, onClick = { menuOpen = false; choosingRoom = true })
                    DropdownMenuItem(
                        text = { Text(if (device.favourite) "Remove from favourites" else "Add to favourites") },
                        onClick = { menuOpen = false; onFavourite(!device.favourite) },
                    )
                }
            }
        }

        if (!device.online) {
            Card(color = Palette.Surface2) {
                Text(
                    "This device is offline. Controls will work again when it reconnects.",
                    color = Palette.TextSoft,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        DeviceControls(device, accent, onCommand)
        SpeakerControls(device, accent, announce, onCommand, onAnnounce)

        val sensors = device.sensors
        if (sensors.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 3) {
                sensors.forEach { s ->
                    Card(radius = 16.dp, modifier = Modifier.weight(1f)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(sensorLabel(s.state.kind), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                            Text(s.state.display(), style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }

        if (device.capabilities.isEmpty()) {
            Text("SmartHommy can't control this device yet.", color = Palette.Muted)
        }
    }

    if (renaming) {
        RenameDialog(device.name, onDismiss = { renaming = false }) { onRename(it); renaming = false }
    }
    if (choosingRoom) {
        RoomDialog(rooms, device.roomId, onDismiss = { choosingRoom = false }, onPick = { onMove(it); choosingRoom = false }) {
            onCreateRoom(it); choosingRoom = false
        }
    }
}

@Composable
private fun DeviceControls(device: Device, accent: androidx.compose.ui.graphics.Color, onCommand: (Command) -> Unit) {
    val onOff = device.cap<OnOff>()
    val brightness = device.cap<Brightness>()
    val temperature = device.cap<ColorTemperature>()
    val colour = device.cap<ColorRgb>()
    val thermostat = device.cap<Thermostat>()
    val position = device.cap<OpenClose>()
    val lock = device.cap<Lock>()
    val isOn = onOff?.state?.on ?: true

    if (brightness != null) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.width(130.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Brightness", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                Text(
                    if (isOn) "${brightness.state.brightness}%" else "Off",
                    style = MaterialTheme.typography.displaySmall,
                )
                Text(device.statusLine(), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            }
            Spacer(Modifier.width(20.dp))
            VerticalLevel(
                value = if (isOn) brightness.state.brightness else 0,
                tint = colour?.takeIf { isOn }?.let { parse(it.state.hex) } ?: Palette.Amber,
                onCommit = { onCommand(Command.SetBrightness(it.coerceAtLeast(1))) },
            )
        }
    }

    if (thermostat != null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ThermostatDial(thermostat, accent) { onCommand(Command.SetThermostat(target = it)) }
        }
        if (thermostat.modes.size > 1) {
            Segmented(
                options = thermostat.modes.map { it to it.replaceFirstChar(Char::uppercase) },
                selected = thermostat.state.mode,
                accent = accent,
            ) { onCommand(Command.SetThermostat(mode = it)) }
        }
    }

    if (temperature != null) {
        WhiteTemperature(temperature, active = isOn, accent = accent) { onCommand(Command.SetColorTemperature(it)) }
    }
    if (colour != null) {
        ColourSwatches(colour.state.hex, accent) { onCommand(Command.SetColor(it)) }
    }
    if (position != null) {
        PositionControl(position.state.percent, accent, onPercent = { onCommand(Command.SetPosition(percent = it)) }) {
            onCommand(Command.SetPosition(action = it))
        }
    }
    if (lock != null) {
        Card {
            Text(
                if (lock.state.locked) "Locked" else "Unlocked",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    if (onOff != null) {
        Button(
            onClick = { onCommand(Command.SetOn(!isOn)) },
            enabled = device.online,
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isOn) accent else Palette.Surface2,
                contentColor = if (isOn) Palette.Ground else Palette.Text,
            ),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Icon(AppIcons.Power, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (isOn) "Turn off" else "Turn on")
        }
    }
}

private fun parse(hex: String) = runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(hex)) }.getOrNull()

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename device") },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it.take(80) }, singleLine = true, label = { Text("Name") })
        },
        confirmButton = { TextButton(onClick = { onSave(text.ifBlank { null }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RoomDialog(rooms: List<Room>, current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit, onCreate: (String) -> Unit) {
    var newRoom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose room") },
        text = {
            Column {
                (listOf<Room?>(null) + rooms).forEach { room ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = room?.id == current, role = Role.RadioButton) { onPick(room?.id) },
                    ) {
                        RadioButton(selected = room?.id == current, onClick = null)
                        Text(room?.name ?: "No room", modifier = Modifier.padding(start = 12.dp))
                    }
                }
                OutlinedTextField(
                    value = newRoom,
                    onValueChange = { newRoom = it.take(60) },
                    singleLine = true,
                    label = { Text("New room") },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(newRoom) }, enabled = newRoom.isNotBlank()) { Text("Add room") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
