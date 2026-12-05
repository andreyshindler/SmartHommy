package com.smarthommy.app.ui.automations

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.AutomationsRepository
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.model.Action
import com.smarthommy.app.data.model.AutomationInput
import com.smarthommy.app.data.model.AutomationRun
import com.smarthommy.app.data.model.Condition
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.HomeSettings
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.data.model.StateMatch
import com.smarthommy.app.data.model.Trigger
import com.smarthommy.app.data.network.userMessage
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.device.ANNOUNCE_MAX
import com.smarthommy.app.ui.device.Segmented
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId

data class AutomationDraft(
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: Trigger = Trigger.Time("07:00"),
    val conditions: List<Condition> = emptyList(),
    val actions: List<Action> = emptyList(),
) {
    /** Everything the server needs is filled in (it still checks the details). */
    fun canSave(devices: List<Device>): Boolean {
        val known = devices.map { it.id }.toSet()
        val matchesOk = (listOf(trigger) + conditions).filterIsInstance<StateMatch>().all { it.deviceId in known }
        val actionsOk = actions.filterIsInstance<Action.Device>().all { it.deviceId in known } &&
            actions.filterIsInstance<Action.Notify>().all { it.message.isNotBlank() } &&
            actions.filterIsInstance<Action.Announce>().all { a -> a.message.isNotBlank() && a.deviceIds.isNotEmpty() && a.deviceIds.all { it in known } }
        return name.isNotBlank() && actions.isNotEmpty() && matchesOk && actionsOk
    }

    fun toInput() = AutomationInput(
        name.trim(),
        enabled,
        trigger,
        conditions,
        actions.map {
            when (it) {
                is Action.Notify -> Action.Notify(it.message.trim(), it.title?.trim()?.ifEmpty { null })
                is Action.Announce -> it.copy(message = it.message.trim())
                else -> it
            }
        },
    )
}

class AutomationEditorViewModel(private val repo: AutomationsRepository, home: HomeRepository, private val id: String?) : ViewModel() {
    private val _ui = MutableStateFlow(EditorUi(AutomationDraft(), isNew = id == null, loading = true))
    val ui = _ui.asStateFlow()
    val home = home.state
    val automations = repo.state
    private val _runs = MutableStateFlow<List<AutomationRun>>(emptyList())
    val runs = _runs.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    init {
        viewModelScope.launch {
            if (!repo.state.value.loaded) repo.refresh()
            if (home.state.value.devices.isEmpty()) home.refresh()
            if (id == null) {
                _ui.update { it.copy(loading = false) }
                return@launch
            }
            val a = repo.state.value.automation(id)
            _ui.update {
                if (a == null) it.copy(loading = false, notFound = true)
                else it.copy(loading = false, draft = AutomationDraft(a.name, a.enabled, a.trigger, a.conditions, a.actions))
            }
            loadRuns()
        }
    }

    private suspend fun loadRuns() {
        val id = id ?: return
        runCatching { repo.runs(id) }.onSuccess { _runs.value = it }
    }

    fun edit(change: (AutomationDraft) -> AutomationDraft) = _ui.update { it.copy(draft = change(it.draft), error = null) }

    fun save() = viewModelScope.launch {
        _ui.update { it.copy(saving = true, error = null) }
        try {
            repo.saveAutomation(id, _ui.value.draft.toInput())
            _ui.update { it.copy(saving = false, done = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(saving = false, error = e.userMessage()) }
        }
    }

    fun delete() = viewModelScope.launch {
        val id = id ?: return@launch
        val failure = repo.deleteAutomation(id)
        if (failure == null) _ui.update { it.copy(done = true) } else _ui.update { it.copy(error = failure) }
    }

    /** Runs the saved version now, without waiting for its trigger. */
    fun runNow() = viewModelScope.launch {
        val id = id ?: return@launch
        _messages.emit(repo.runAutomation(id))
        loadRuns()
    }
}

@Composable
fun AutomationEditorRoute(automationId: String?, onDone: () -> Unit, onMessage: suspend (String) -> Unit) {
    val vm = containerViewModel(key = "automation-${automationId ?: "new"}") { AutomationEditorViewModel(it.automations, it.home, automationId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val automations by vm.automations.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onDone() }
    LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }
    AutomationEditorScreen(
        ui = ui,
        devices = home.devices,
        scenes = automations.scenes,
        settings = automations.settings,
        runs = runs,
        running = automationId != null && automationId in automations.running,
        onEdit = vm::edit,
        onSave = vm::save,
        onDelete = vm::delete,
        onRun = vm::runNow,
        onBack = onDone,
    )
}

private val ForPresets = listOf(0, 1, 2, 5, 10, 15, 30, 60, 120, 240, 480)
private val DelayPresets = listOf(5, 10, 30, 60, 120, 300, 600, 900, 1800, 3600)
private val OffsetPresets = (-120..120 step 15).toList()

/** Moves to the previous / next preset, from wherever [value] is. */
private fun step(presets: List<Int>, value: Int, up: Boolean): Int? =
    if (up) presets.firstOrNull { it > value } else presets.lastOrNull { it < value }

@Composable
fun AutomationEditorScreen(
    ui: EditorUi<AutomationDraft>,
    devices: List<Device>,
    scenes: List<Scene>,
    settings: HomeSettings?,
    runs: List<AutomationRun>,
    running: Boolean,
    onEdit: ((AutomationDraft) -> AutomationDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onRun: () -> Unit,
    onBack: () -> Unit,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val draft = ui.draft
    var pickingDevice by remember { mutableStateOf(false) }
    var pickingScene by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun setCondition(i: Int, c: Condition) = onEdit { d -> d.copy(conditions = d.conditions.mapIndexed { j, x -> if (j == i) c else x }) }
    fun setAction(i: Int, a: Action) = onEdit { d -> d.copy(actions = d.actions.mapIndexed { j, x -> if (j == i) a else x }) }
    val firstDevice = devices.firstOrNull()

    EditorFrame(
        title = if (ui.isNew) "New automation" else "Edit automation",
        ui = ui,
        canSave = draft.canSave(devices),
        onBack = onBack,
        onSave = onSave,
    ) {
        OutlinedTextField(
            value = draft.name,
            onValueChange = { v -> onEdit { it.copy(name = v.take(80)) } },
            label = { Text("Name") },
            placeholder = { Text("Porch light at sunset") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(draft.enabled, role = Role.Switch) { on -> onEdit { it.copy(enabled = on) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("On", modifier = Modifier.weight(1f))
            Switch(
                checked = draft.enabled,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Amber, checkedThumbColor = Palette.Ground),
            )
        }

        // WHEN
        EditorSection("WHEN", Palette.Blue)
        Segmented(
            listOf("time" to "Time", "sun" to "Sun", "device" to "Device", "presence" to "Home"),
            when (draft.trigger) {
                is Trigger.Time -> "time"
                is Trigger.Sun -> "sun"
                is Trigger.DeviceState -> "device"
                is Trigger.Presence -> "presence"
            },
            Palette.Blue,
        ) { type ->
            onEdit { d ->
                d.copy(
                    trigger = when (type) {
                        "time" -> d.trigger as? Trigger.Time ?: Trigger.Time("07:00")
                        "sun" -> d.trigger as? Trigger.Sun ?: Trigger.Sun("sunset")
                        "presence" -> d.trigger as? Trigger.Presence ?: Trigger.Presence("arrive")
                        else -> d.trigger as? Trigger.DeviceState ?: firstDevice?.defaultMatch()?.let { m ->
                            Trigger.DeviceState(m.deviceId, m.attribute, m.op, m.value)
                        } ?: Trigger.DeviceState("", "on", "eq", JsonPrimitive(true))
                    },
                )
            }
        }
        TriggerEditor(draft.trigger, devices, settings) { t -> onEdit { it.copy(trigger = t) } }

        // ONLY IF
        EditorSection("ONLY IF", Palette.Blue, "Optional. Every condition must hold when it triggers.")
        draft.conditions.forEachIndexed { i, c ->
            ItemCard(conditionTitle(c), onRemove = { onEdit { d -> d.copy(conditions = d.conditions.filterIndexed { j, _ -> j != i }) } }) {
                ConditionEditor(c, devices) { setCondition(i, it) }
            }
        }
        val addCondition = { c: Condition -> onEdit { d -> d.copy(conditions = d.conditions + c) } }
        AddButtons(
            "Time window" to { addCondition(Condition.TimeWindow("22:00", "06:00")) },
            "Days" to { addCondition(Condition.OnDays(listOf(1, 2, 3, 4, 5))) },
            "Dark / light" to { addCondition(Condition.Sun("down")) },
            "Home / away" to { addCondition(Condition.Presence("away")) },
            "Device state" to firstDevice?.let { d ->
                { d.defaultMatch().let { m -> addCondition(Condition.State(m.deviceId, m.attribute, m.op, m.value)) } }
            },
        )

        // THEN
        EditorSection("THEN", Palette.Amber, "Steps run in order.")
        draft.actions.forEachIndexed { i, a ->
            ItemCard(actionTitle(a, i), onRemove = { onEdit { d -> d.copy(actions = d.actions.filterIndexed { j, _ -> j != i }) } }) {
                ActionEditor(a, devices, scenes) { setAction(i, it) }
            }
        }
        AddButtons(
            "Device" to { pickingDevice = true },
            "Scene" to scenes.takeIf { it.isNotEmpty() }?.let { { pickingScene = true } },
            "Wait" to { onEdit { d -> d.copy(actions = d.actions + Action.Delay(60)) } },
            "Notify" to { onEdit { d -> d.copy(actions = d.actions + Action.Notify("")) } },
            "Announce" to devices.firstOrNull { it.isSpeaker }?.let { speaker ->
                { onEdit { d -> d.copy(actions = d.actions + Action.Announce(listOf(speaker.id), "")) } }
            },
        )

        if (!ui.isNew) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 20.dp)) {
                OutlinedButton(onClick = onRun, enabled = !running, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(if (running) "Running…" else "Run now")
                }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("Delete", color = Palette.Coral)
                }
            }
            if (runs.isNotEmpty()) RecentRuns(runs, now, zone)
        }
    }

    if (pickingDevice) {
        DevicePickerDialog(
            "Control a device",
            devices.filter { it.settableCapabilities().isNotEmpty() },
            onPick = { d ->
                pickingDevice = false
                d.firstCommand()?.let { cmd -> onEdit { it.copy(actions = it.actions + Action.Device(d.id, cmd)) } }
            },
            onDismiss = { pickingDevice = false },
        )
    }
    if (pickingScene) {
        ScenePickerDialog(scenes, onPick = { s ->
            pickingScene = false
            onEdit { it.copy(actions = it.actions + Action.RunScene(s.id)) }
        }) { pickingScene = false }
    }
    if (confirmDelete) {
        ConfirmDelete("Delete ${draft.name.ifBlank { "this automation" }}?", "It stops running. This can't be undone.", onConfirm = onDelete) {
            confirmDelete = false
        }
    }
}

@Composable
private fun TriggerEditor(t: Trigger, devices: List<Device>, settings: HomeSettings?, onChange: (Trigger) -> Unit) {
    Card(Modifier.fillMaxWidth(), radius = 18.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (t) {
                is Trigger.Time -> {
                    TimeField("At", t.at) { onChange(t.copy(at = it)) }
                    DaysPicker(t.days) { onChange(t.copy(days = it)) }
                }
                is Trigger.Sun -> {
                    if (settings != null && !settings.hasLocation) {
                        Text(
                            "Set your home location in Settings, so SmartHommy knows when the sun rises and sets.",
                            color = Palette.Coral,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Segmented(listOf("sunrise" to "Sunrise", "sunset" to "Sunset"), t.event, Palette.Blue) { onChange(t.copy(event = it)) }
                    Stepper(
                        "When",
                        when {
                            t.offsetMinutes == 0 -> "On time"
                            t.offsetMinutes < 0 -> "${describeOffset(t.offsetMinutes)} before"
                            else -> "${describeOffset(t.offsetMinutes)} after"
                        },
                        onMinus = step(OffsetPresets, t.offsetMinutes, up = false)?.let { { onChange(t.copy(offsetMinutes = it)) } },
                        onPlus = step(OffsetPresets, t.offsetMinutes, up = true)?.let { { onChange(t.copy(offsetMinutes = it)) } },
                    )
                    DaysPicker(t.days) { onChange(t.copy(days = it)) }
                }
                is Trigger.Presence -> {
                    Segmented(listOf("arrive" to "Someone arrives", "leave" to "Everyone leaves"), t.event, Palette.Blue) {
                        onChange(t.copy(event = it))
                    }
                    Text(
                        "Phones with Settings → Arrive & leave turned on tell your server when they cross the circle around home.",
                        color = Palette.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                is Trigger.DeviceState -> {
                    MatchEditor(Match(t.deviceId, t.attribute, t.op, t.value), devices, eventWording = true) { m ->
                        onChange(t.copy(deviceId = m.deviceId, attribute = m.attribute, op = m.op, value = m.value))
                    }
                    Stepper(
                        "For",
                        if (t.forMinutes == 0) "Right away" else describeOffset(t.forMinutes),
                        onMinus = step(ForPresets, t.forMinutes, up = false)?.let { { onChange(t.copy(forMinutes = it)) } },
                        onPlus = step(ForPresets, t.forMinutes, up = true)?.let { { onChange(t.copy(forMinutes = it)) } },
                    )
                }
            }
            Text(describeTrigger(t, devices), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun conditionTitle(c: Condition) = when (c) {
    is Condition.TimeWindow -> "Time window"
    is Condition.OnDays -> "Days"
    is Condition.Sun -> "Dark or light"
    is Condition.State -> "Device state"
    is Condition.Presence -> "Home or away"
}

@Composable
private fun ConditionEditor(c: Condition, devices: List<Device>, onChange: (Condition) -> Unit) {
    when (c) {
        is Condition.TimeWindow -> {
            TimeField("After", c.after) { onChange(c.copy(after = it)) }
            TimeField("Before", c.before) { onChange(c.copy(before = it)) }
        }
        // A days condition needs at least one day; "none" and "all" both mean every day.
        is Condition.OnDays -> DaysPicker(c.days) { onChange(c.copy(days = it ?: (0..6).toList())) }
        is Condition.Presence -> Segmented(listOf("home" to "Someone's home", "away" to "Nobody's home"), c.state, Palette.Blue) {
            onChange(c.copy(state = it))
        }
        is Condition.Sun -> Segmented(listOf("down" to "While it's dark", "up" to "While it's light"), c.state, Palette.Blue) {
            onChange(c.copy(state = it))
        }
        is Condition.State -> MatchEditor(Match(c.deviceId, c.attribute, c.op, c.value), devices, eventWording = false) { m ->
            onChange(c.copy(deviceId = m.deviceId, attribute = m.attribute, op = m.op, value = m.value))
        }
    }
    Text(describeCondition(c, devices), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
}

private fun actionTitle(a: Action, i: Int) = "${i + 1}. " + when (a) {
    is Action.Device -> "Control a device"
    is Action.RunScene -> "Run a scene"
    is Action.Delay -> "Wait"
    is Action.Notify -> "Send a notification"
    is Action.Announce -> "Announce on speakers"
}

@Composable
private fun ActionEditor(a: Action, devices: List<Device>, scenes: List<Scene>, onChange: (Action) -> Unit) {
    when (a) {
        is Action.Device -> {
            var picking by remember { mutableStateOf(false) }
            val device = devices.firstOrNull { it.id == a.deviceId }
            PickerRow("Device", device?.name ?: "Choose…", onClick = { picking = true })
            DeviceCommandEditor(device, a.command) { onChange(a.copy(command = it)) }
            if (picking) {
                DevicePickerDialog(
                    "Control a device",
                    devices.filter { it.settableCapabilities().isNotEmpty() },
                    onPick = { d ->
                        picking = false
                        d.firstCommand()?.let { onChange(Action.Device(d.id, it)) }
                    },
                    onDismiss = { picking = false },
                )
            }
        }
        is Action.RunScene -> {
            var picking by remember { mutableStateOf(false) }
            val scene = scenes.firstOrNull { it.id == a.sceneId }
            PickerRow("Scene", scene?.name ?: "Choose…", onClick = { picking = true })
            if (picking) ScenePickerDialog(scenes, onPick = { s -> picking = false; onChange(Action.RunScene(s.id)) }) { picking = false }
        }
        is Action.Delay -> Stepper(
            "Wait",
            describeDuration(a.seconds),
            onMinus = step(DelayPresets, a.seconds, up = false)?.let { { onChange(Action.Delay(it)) } },
            onPlus = step(DelayPresets, a.seconds, up = true)?.let { { onChange(Action.Delay(it)) } },
        )
        is Action.Notify -> Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = a.message,
                onValueChange = { v -> onChange(a.copy(message = v.take(240))) },
                label = { Text("Message") },
                placeholder = { Text("The front door is still open") },
                isError = a.message.isBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = a.title.orEmpty(),
                onValueChange = { v -> onChange(a.copy(title = v.take(60))) },
                label = { Text("Title (optional)") },
                placeholder = { Text("The automation's name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Goes to every phone with SmartHommy and notifications on (Settings → Notifications).",
                color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is Action.Announce -> AnnounceEditor(a, devices, onChange)
    }
}

/** Typical announcement volumes; null keeps each speaker's own volume. */
private val AnnounceVolumes = listOf<Int?>(null, 30, 50, 70, 100)

@Composable
private fun AnnounceEditor(a: Action.Announce, devices: List<Device>, onChange: (Action) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val speakers = devices.filter { it.isSpeaker }
    PickerRow("Speakers", if (a.deviceIds.isEmpty()) "Choose…" else speakerNames(a.deviceIds, devices), onClick = { picking = true })
    OutlinedTextField(
        value = a.message,
        onValueChange = { v -> onChange(a.copy(message = v.take(ANNOUNCE_MAX))) },
        label = { Text("Say") },
        placeholder = { Text("The washing machine has finished") },
        isError = a.message.isBlank(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text("Volume", color = Palette.TextSoft)
    // A volume set elsewhere (e.g. through the API) gets its own chip, so the choice always shows.
    val volumes = (AnnounceVolumes + a.volume).distinct().sortedBy { it ?: -1 }
    Chips(volumes.map { (it ?: -1) to (it?.let { v -> "$v%" } ?: "As is") }, a.volume ?: -1) { v ->
        onChange(a.copy(volume = v.takeIf { it >= 0 }))
    }
    Text(
        "Stops whatever the speakers are playing, then puts their volume back.",
        color = Palette.Muted,
        style = MaterialTheme.typography.bodySmall,
    )
    if (picking) {
        SpeakerPickerDialog(speakers, a.deviceIds, onDone = { ids -> picking = false; onChange(a.copy(deviceIds = ids)) }) { picking = false }
    }
}

@Composable
private fun SpeakerPickerDialog(speakers: List<Device>, selected: List<String>, onDone: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(selected.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Announce on") },
        text = {
            if (speakers.isEmpty()) {
                Text("No speakers yet. Connect Google Cast speakers in Integrations.", color = Palette.Muted)
            } else {
                LazyColumn {
                    items(speakers, key = { it.id }) { d ->
                        val on = d.id in chosen
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(on, role = Role.Checkbox) { chosen = if (it) chosen + d.id else chosen - d.id }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = null)
                            Text(d.name, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        },
        // Keep the server's order of speakers, not the order they were ticked.
        confirmButton = {
            TextButton(onClick = { onDone(speakers.map { it.id }.filter { it in chosen }) }, enabled = chosen.isNotEmpty()) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ScenePickerDialog(scenes: List<Scene>, onPick: (Scene) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Run a scene") },
        text = {
            LazyColumn {
                items(scenes, key = { it.id }) { s ->
                    Text(
                        s.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { onPick(s) }
                            .padding(horizontal = 8.dp, vertical = 14.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RecentRuns(runs: List<AutomationRun>, now: Instant, zone: ZoneId) {
    SectionLabel("Recent runs", Modifier.padding(top = 20.dp))
    Card(Modifier.fillMaxWidth(), radius = 18.dp) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            runs.take(10).forEachIndexed { i, run ->
                if (i > 0) HorizontalDivider(color = Palette.Border)
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row {
                        Text(
                            relativeTime(run.at, now, zone).replaceFirstChar { it.uppercase() },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            if (run.ok) "OK" else "Problem",
                            color = if (run.ok) Palette.Teal else Palette.Coral,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    val detail = listOfNotNull(if (run.source == "manual") "Run by hand" else null, run.error).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
