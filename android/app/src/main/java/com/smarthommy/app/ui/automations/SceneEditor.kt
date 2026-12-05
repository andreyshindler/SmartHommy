package com.smarthommy.app.ui.automations

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.AutomationsRepository
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.SceneAction
import com.smarthommy.app.data.model.SceneInput
import com.smarthommy.app.data.network.userMessage
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SceneDraft(
    val name: String = "",
    val icon: String = "sparkle",
    val actions: List<SceneAction> = emptyList(),
) {
    val canSave get() = name.isNotBlank() && actions.isNotEmpty()
}

data class EditorUi<T>(
    val draft: T,
    val isNew: Boolean,
    val loading: Boolean = false,
    val notFound: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
    val done: Boolean = false,
)

class SceneEditorViewModel(private val repo: AutomationsRepository, home: HomeRepository, private val id: String?) : ViewModel() {
    private val _ui = MutableStateFlow(EditorUi(SceneDraft(), isNew = id == null, loading = id != null))
    val ui = _ui.asStateFlow()
    val home = home.state
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    init {
        if (id != null) viewModelScope.launch {
            if (repo.state.value.scene(id) == null) repo.refresh()
            val scene = repo.state.value.scene(id)
            _ui.update {
                if (scene == null) it.copy(loading = false, notFound = true)
                else it.copy(loading = false, draft = SceneDraft(scene.name, scene.icon ?: "sparkle", scene.actions))
            }
        }
    }

    fun edit(change: (SceneDraft) -> SceneDraft) = _ui.update { it.copy(draft = change(it.draft), error = null) }

    fun save() = viewModelScope.launch {
        val d = _ui.value.draft
        _ui.update { it.copy(saving = true, error = null) }
        try {
            repo.saveScene(id, SceneInput(d.name.trim(), d.icon, d.actions))
            _ui.update { it.copy(saving = false, done = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(saving = false, error = e.userMessage()) }
        }
    }

    fun delete() = viewModelScope.launch {
        val id = id ?: return@launch
        val failure = repo.deleteScene(id)
        if (failure == null) _ui.update { it.copy(done = true) } else _ui.update { it.copy(error = failure) }
    }

    fun run() = viewModelScope.launch { id?.let { _messages.emit(repo.runScene(it)) } }
}

@Composable
fun SceneEditorRoute(sceneId: String?, onDone: () -> Unit, onMessage: suspend (String) -> Unit) {
    val vm = containerViewModel(key = "scene-${sceneId ?: "new"}") { SceneEditorViewModel(it.automations, it.home, sceneId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onDone() }
    LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }
    SceneEditorScreen(ui, home.devices, vm::edit, vm::save, vm::delete, vm::run, onBack = onDone)
}

@Composable
fun SceneEditorScreen(
    ui: EditorUi<SceneDraft>,
    devices: List<Device>,
    onEdit: ((SceneDraft) -> SceneDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onRun: () -> Unit,
    onBack: () -> Unit,
) {
    val draft = ui.draft
    var picking by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    EditorFrame(
        title = if (ui.isNew) "New scene" else "Edit scene",
        ui = ui,
        canSave = draft.canSave,
        onBack = onBack,
        onSave = onSave,
    ) {
        OutlinedTextField(
            value = draft.name,
            onValueChange = { v -> onEdit { it.copy(name = v.take(60)) } },
            label = { Text("Name") },
            placeholder = { Text("Movie night") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        IconChoices(draft.icon) { icon -> onEdit { it.copy(icon = icon) } }

        EditorSection("SETS", Palette.Amber, "Each device changes at the same time. Add a device twice to set more than one thing on it.")
        draft.actions.forEachIndexed { i, action ->
            val device = devices.firstOrNull { it.id == action.deviceId }
            ItemCard(device?.name ?: "Removed device", onRemove = { onEdit { d -> d.copy(actions = d.actions.filterIndexed { j, _ -> j != i }) } }) {
                DeviceCommandEditor(device, action.command) { cmd ->
                    onEdit { d -> d.copy(actions = d.actions.mapIndexed { j, a -> if (j == i) a.copy(command = cmd) else a }) }
                }
            }
        }
        AddButtons("Device" to { picking = true })

        if (!ui.isNew) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 20.dp)) {
                OutlinedButton(onClick = onRun, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Run now") }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("Delete", color = Palette.Coral)
                }
            }
        }
    }
    if (picking) {
        DevicePickerDialog(
            "Add a device",
            devices.filter { it.settableCapabilities().isNotEmpty() },
            onPick = { d ->
                picking = false
                d.firstCommand()?.let { cmd -> onEdit { it.copy(actions = it.actions + SceneAction(d.id, cmd)) } }
            },
            onDismiss = { picking = false },
        )
    }
    if (confirmDelete) {
        ConfirmDelete("Delete ${draft.name.ifBlank { "this scene" }}?", "Its devices stay as they are.", onConfirm = onDelete) { confirmDelete = false }
    }
}

/** Header with back and Save, then a scrolling column of [content]. */
@Composable
fun <T> EditorFrame(
    title: String,
    ui: EditorUi<T>,
    canSave: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
        ) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Button(
                onClick = onSave,
                enabled = canSave && !ui.saving && !ui.loading && !ui.notFound,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Amber, contentColor = Palette.Ground),
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                if (ui.saving) CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Ground, strokeWidth = 2.dp) else Text("Save")
            }
        }
        when {
            ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            ui.notFound -> Text("This was deleted.", color = Palette.Muted, modifier = Modifier.padding(20.dp))
            else -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (ui.error != null) {
                    Text(ui.error, color = Palette.Coral, style = MaterialTheme.typography.bodyMedium)
                }
                content()
            }
        }
    }
}

@Composable
fun IconChoices(selected: String, icons: List<Pair<String, ImageVector>> = AppIcons.sceneIcons, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
        icons.forEach { (name, icon) ->
            val on = name == selected
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (on) Palette.Amber else Palette.Surface2)
                    .border(1.dp, if (on) Palette.Amber else Palette.Border, RoundedCornerShape(13.dp))
                    .clickable(role = Role.RadioButton) { onSelect(name) }
                    .semantics {
                        contentDescription = "Icon: $name"
                        this.selected = on
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = if (on) Palette.Ground else Palette.TextSoft, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
fun ConfirmDelete(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text("Delete", color = Palette.Coral) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
