package com.smarthommy.app.ui.automations

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.AutomationsRepository
import com.smarthommy.app.data.AutomationsState
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.model.Automation
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.PillToggle
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.device.Segmented
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

class AutomationsViewModel(private val repo: AutomationsRepository, home: HomeRepository) : ViewModel() {
    val state = repo.state
    val home = home.state
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()
    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    init {
        viewModelScope.launch {
            repo.refresh()
            if (home.state.value.devices.isEmpty()) home.refresh()
        }
    }

    fun refresh() = viewModelScope.launch {
        _refreshing.value = true
        repo.refresh()
        _refreshing.value = false
    }

    fun runScene(id: String) = viewModelScope.launch { _messages.emit(repo.runScene(id)) }

    fun setEnabled(id: String, enabled: Boolean) = viewModelScope.launch {
        repo.setEnabled(id, enabled)?.let { _messages.emit(it) }
    }
}

enum class AutomationsTab { Automations, Scenes }

@Composable
fun AutomationsRoute(
    onOpenAutomation: (String?) -> Unit,
    onOpenScene: (String?) -> Unit,
    onMessage: suspend (String) -> Unit,
) {
    val vm = containerViewModel { AutomationsViewModel(it.automations, it.home) }
    val state by vm.state.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }
    var tab by rememberSaveable { mutableStateOf(AutomationsTab.Automations) }
    AutomationsScreen(
        state = state,
        devices = home.devices,
        tab = tab,
        onTab = { tab = it },
        refreshing = refreshing,
        onRefresh = vm::refresh,
        onOpenAutomation = onOpenAutomation,
        onToggle = vm::setEnabled,
        onOpenScene = onOpenScene,
        onRunScene = vm::runScene,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationsScreen(
    state: AutomationsState,
    devices: List<Device>,
    tab: AutomationsTab,
    onTab: (AutomationsTab) -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenAutomation: (String?) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenScene: (String?) -> Unit,
    onRunScene: (String) -> Unit,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val add = { if (tab == AutomationsTab.Automations) onOpenAutomation(null) else onOpenScene(null) }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(2) }) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                    Text(
                        "Automations",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    AddButton(if (tab == AutomationsTab.Automations) "New automation" else "New scene", add)
                }
            }
            item(span = { GridItemSpan(2) }) {
                Box(Modifier.padding(bottom = 6.dp)) {
                    Segmented(
                        options = listOf(
                            AutomationsTab.Automations.name to "Automations · ${state.automations.size}",
                            AutomationsTab.Scenes.name to "Scenes · ${state.scenes.size}",
                        ),
                        selected = tab.name,
                        accent = Palette.Amber,
                        onSelect = { onTab(AutomationsTab.valueOf(it)) },
                    )
                }
            }
            when {
                state.loading -> item(span = { GridItemSpan(2) }) {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                state.error != null && !state.loaded -> item(span = { GridItemSpan(2) }) {
                    Empty(state.error, "Try again", onRefresh)
                }
                tab == AutomationsTab.Automations -> {
                    if (state.automations.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            Empty(
                                "Automations run things for you: lights on at sunset, heating down when everyone's asleep, " +
                                    "a lamp when the hall sensor sees motion.",
                                "New automation",
                            ) { onOpenAutomation(null) }
                        }
                    }
                    items(state.automations, key = { it.id }, span = { GridItemSpan(2) }) { a ->
                        AutomationCard(
                            a,
                            devices,
                            state.scenes,
                            running = a.id in state.running,
                            meta = automationMeta(a, now, zone),
                            onOpen = { onOpenAutomation(a.id) },
                            onToggle = { onToggle(a.id, !a.enabled) },
                        )
                    }
                }
                else -> {
                    if (state.scenes.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            Empty(
                                "A scene sets several devices at once, like \"Movie night\": lamps dimmed, blinds closed. " +
                                    "Run it with one tap, or from an automation.",
                                "New scene",
                            ) { onOpenScene(null) }
                        }
                    }
                    items(state.scenes, key = { it.id }) { scene ->
                        SceneTile(
                            scene,
                            running = scene.id in state.running,
                            onRun = { onRunScene(scene.id) },
                            onEdit = { onOpenScene(scene.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddButton(description: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Amber),
    ) {
        Icon(AppIcons.Plus, contentDescription = description, tint = Palette.Ground, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun Empty(text: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(text, color = Palette.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(containerColor = Palette.Amber, contentColor = Palette.Ground),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(action) }
    }
}

@Composable
fun AutomationCard(
    a: Automation,
    devices: List<Device>,
    scenes: List<Scene>,
    running: Boolean,
    meta: String,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    val dim = if (a.enabled) Color.Unspecified else Palette.Muted
    Card(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable(onClickLabel = "Edit", onClick = onOpen)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val problem = a.problems.firstOrNull()
                    Text(
                        when {
                            running -> "Running…"
                            problem != null -> problem
                            !a.enabled -> "Off"
                            else -> meta
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            problem != null -> Palette.Coral
                            a.lastStatus == "error" && a.enabled -> Palette.Coral
                            else -> Palette.Muted
                        },
                        maxLines = 2,
                    )
                }
                PillToggle(on = a.enabled, label = "${a.name} enabled", onToggle = onToggle, onTrack = Palette.Amber.copy(alpha = 0.3f))
            }
            Rule("WHEN", Palette.Blue, describeTrigger(a.trigger, devices) + a.conditions.joinToString("") { ", " + describeCondition(it, devices).lowercase() }, dim)
            Rule("THEN", Palette.Amber, a.actions.joinToString(" · ") { describeAction(it, devices, scenes) }, dim)
        }
    }
}

@Composable
private fun Rule(label: String, color: Color, text: String, textColor: Color) {
    Row(Modifier.padding(end = 8.dp)) {
        Text(
            label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(48.dp).padding(top = 2.dp),
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (textColor == Color.Unspecified) Palette.TextSoft else textColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SceneTile(scene: Scene, running: Boolean, onRun: () -> Unit, onEdit: () -> Unit) {
    val devices = scene.actions.map { it.deviceId }.distinct().size
    Card(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(role = Role.Button, onClickLabel = "Run ${scene.name}", onClick = onRun)
            .semantics { contentDescription = "${scene.name}, $devices ${if (devices == 1) "device" else "devices"}" },
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(if (running) Palette.Amber else Palette.Surface2),
                    contentAlignment = Alignment.Center,
                ) {
                    if (running) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Ground, strokeWidth = 2.dp)
                    } else {
                        Icon(AppIcons.forScene(scene.icon), contentDescription = null, tint = Palette.Amber, modifier = Modifier.size(20.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEdit, modifier = Modifier.size(44.dp).padding(end = 4.dp)) {
                    Icon(AppIcons.Edit, contentDescription = "Edit ${scene.name}", tint = Palette.Muted, modifier = Modifier.size(18.dp))
                }
            }
            Column(Modifier.padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(scene.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "$devices ${if (devices == 1) "device" else "devices"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Muted,
                )
            }
        }
    }
}
