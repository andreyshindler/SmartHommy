package com.smarthommy.app.ui.rooms

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.HomeState
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.automations.ConfirmDelete
import com.smarthommy.app.ui.automations.EditorFrame
import com.smarthommy.app.ui.automations.EditorSection
import com.smarthommy.app.ui.automations.EditorUi
import com.smarthommy.app.ui.automations.IconChoices
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/* ------------------------------ Room list ------------------------------ */

@Composable
fun RoomsRoute(onBack: () -> Unit, onOpenRoom: (String?) -> Unit, onMessage: suspend (String) -> Unit) {
    val container = appContainer()
    val home by container.home.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (home.devices.isEmpty()) container.home.refresh() }
    RoomsScreen(
        state = home,
        onBack = onBack,
        onOpenRoom = onOpenRoom,
        onMove = { id, by -> scope.launch { container.home.moveRoom(id, by)?.let { onMessage(it) } } },
    )
}

internal fun deviceCount(n: Int) = when (n) {
    0 -> "No devices"
    1 -> "1 device"
    else -> "$n devices"
}

@Composable
fun RoomsScreen(state: HomeState, onBack: () -> Unit, onOpenRoom: (String?) -> Unit, onMove: (String, Int) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Text(
                "Rooms",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 14.dp).weight(1f).semantics { heading() },
            )
            SquareIconButton(AppIcons.Plus, "Add room", { onOpenRoom(null) })
        }
        if (state.loading && state.rooms.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (state.rooms.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("No rooms yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Rooms group your devices on the Home tab, and Google Home uses them too: “Hey Google, turn off the kitchen.”",
                        color = Palette.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = { onOpenRoom(null) },
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Amber, contentColor = Palette.Ground),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Add a room") }
                }
            }
            return@Column
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, end = 4.dp)) {
                state.rooms.forEachIndexed { i, room ->
                    if (i > 0) HorizontalDivider(color = Palette.Border, modifier = Modifier.padding(end = 12.dp))
                    RoomRow(
                        room = room,
                        devices = state.devices.count { it.roomId == room.id },
                        first = i == 0,
                        last = i == state.rooms.lastIndex,
                        onOpen = { onOpenRoom(room.id) },
                        onMove = { by -> onMove(room.id, by) },
                    )
                }
            }
        }
        val loose = state.devices.count { it.roomId == null }
        Text(
            buildString {
                append("The Home tab shows rooms in this order.")
                if (loose > 0) append(" ${deviceCount(loose)} ${if (loose == 1) "isn't" else "aren't"} in a room yet.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Muted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun RoomRow(room: Room, devices: Int, first: Boolean, last: Boolean, onOpen: () -> Unit, onMove: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = 64.dp)
                .clickable(role = Role.Button, onClickLabel = "Edit ${room.name}", onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).background(Palette.Surface2, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.forRoom(room.icon), contentDescription = null, tint = Palette.Amber, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.padding(start = 14.dp)) {
                Text(room.name, style = MaterialTheme.typography.bodyLarge)
                Text(deviceCount(devices), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
        }
        IconButton(onClick = { onMove(-1) }, enabled = !first) {
            Icon(AppIcons.Back, contentDescription = "Move ${room.name} up", modifier = Modifier.size(18.dp).rotate(90f),
                tint = if (first) Palette.Track else Palette.TextSoft)
        }
        IconButton(onClick = { onMove(1) }, enabled = !last) {
            Icon(AppIcons.Back, contentDescription = "Move ${room.name} down", modifier = Modifier.size(18.dp).rotate(-90f),
                tint = if (last) Palette.Track else Palette.TextSoft)
        }
    }
}

/* ------------------------------ Room editor ------------------------------ */

data class RoomDraft(val name: String = "", val icon: String = "sofa", val deviceIds: Set<String> = emptySet()) {
    val canSave get() = name.isNotBlank()
}

class RoomEditorViewModel(private val home: HomeRepository, private val id: String?) : ViewModel() {
    private val _ui = MutableStateFlow(EditorUi(RoomDraft(), isNew = id == null, loading = id != null))
    val ui = _ui.asStateFlow()
    val state = home.state

    init {
        if (id != null) viewModelScope.launch {
            if (home.state.value.rooms.none { it.id == id }) home.refresh()
            val s = home.state.value
            val room = s.rooms.firstOrNull { it.id == id }
            _ui.update {
                if (room == null) {
                    it.copy(loading = false, notFound = true)
                } else {
                    it.copy(
                        loading = false,
                        draft = RoomDraft(room.name, room.icon ?: "sofa", s.devices.filter { d -> d.roomId == id }.map { d -> d.id }.toSet()),
                    )
                }
            }
        } else if (home.state.value.devices.isEmpty()) {
            viewModelScope.launch { home.refresh() }
        }
    }

    fun edit(change: (RoomDraft) -> RoomDraft) = _ui.update { it.copy(draft = change(it.draft), error = null) }

    fun save() = viewModelScope.launch {
        val d = _ui.value.draft
        _ui.update { it.copy(saving = true, error = null) }
        val failure = home.saveRoom(id, d.name, d.icon, d.deviceIds)
        _ui.update { if (failure == null) it.copy(saving = false, done = true) else it.copy(saving = false, error = failure) }
    }

    fun delete() = viewModelScope.launch {
        val id = id ?: return@launch
        val failure = home.deleteRoom(id)
        _ui.update { if (failure == null) it.copy(done = true) else it.copy(error = failure) }
    }
}

/** The line under a device in the room editor; null when nothing changes and it's in this room. */
internal fun roomNote(checked: Boolean, otherRoom: String?, inThisRoom: Boolean): String? = when {
    otherRoom != null -> if (checked) "Moves here from $otherRoom" else "In $otherRoom"
    inThisRoom -> if (checked) null else "Leaves this room"
    else -> if (checked) "Moves here" else "No room"
}

@Composable
fun RoomEditorRoute(roomId: String?, onDone: () -> Unit) {
    val vm = containerViewModel(key = "room-${roomId ?: "new"}") { RoomEditorViewModel(it.home, roomId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val home by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onDone() }
    RoomEditorScreen(ui, roomId, home.devices, home.rooms, vm::edit, vm::save, vm::delete, onBack = onDone)
}

@Composable
fun RoomEditorScreen(
    ui: EditorUi<RoomDraft>,
    roomId: String?,
    devices: List<Device>,
    rooms: List<Room>,
    onEdit: ((RoomDraft) -> RoomDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
) {
    val draft = ui.draft
    var confirmDelete by remember { mutableStateOf(false) }
    val roomName = rooms.associate { it.id to it.name }
    EditorFrame(
        title = if (ui.isNew) "New room" else "Edit room",
        ui = ui,
        canSave = draft.canSave,
        onBack = onBack,
        onSave = onSave,
    ) {
        OutlinedTextField(
            value = draft.name,
            onValueChange = { v -> onEdit { it.copy(name = v.take(60)) } },
            label = { Text("Name") },
            placeholder = { Text("Living room") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        IconChoices(draft.icon, AppIcons.roomIcons) { icon -> onEdit { it.copy(icon = icon) } }

        EditorSection(
            "DEVICES",
            Palette.Amber,
            "Tick the devices in this room. A device that's in another room moves here.",
        )
        if (devices.isEmpty()) {
            Text("No devices yet. Connect an integration first.", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 12.dp)) {
                    devices.sortedBy { it.name.lowercase() }.forEachIndexed { i, d ->
                        if (i > 0) HorizontalDivider(color = Palette.Border)
                        val checked = d.id in draft.deviceIds
                        val elsewhere = d.roomId?.takeIf { it != roomId }?.let { roomName[it] }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .toggleable(value = checked, role = Role.Checkbox) { on ->
                                    onEdit { r -> r.copy(deviceIds = if (on) r.deviceIds + d.id else r.deviceIds - d.id) }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Icon(AppIcons.forKind(d.kind), contentDescription = null, tint = Palette.TextSoft, modifier = Modifier.padding(start = 12.dp).size(20.dp))
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(d.name, style = MaterialTheme.typography.bodyLarge)
                                val note = roomNote(checked, elsewhere, inThisRoom = roomId != null && d.roomId == roomId)
                                if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = if (checked) Palette.Amber else Palette.Muted)
                            }
                        }
                    }
                }
            }
        }
        if (!ui.isNew) {
            OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 48.dp)) {
                Text("Delete room", color = Palette.Coral)
            }
        }
    }
    if (confirmDelete) {
        ConfirmDelete(
            "Delete ${draft.name.ifBlank { "this room" }}?",
            "Its devices stay, without a room. Automations and scenes aren't affected.",
            onConfirm = onDelete,
        ) { confirmDelete = false }
    }
}
