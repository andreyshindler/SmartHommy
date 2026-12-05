package com.smarthommy.app.ui.integrations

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.IntegrationsRepository
import com.smarthommy.app.data.IntegrationsState
import com.smarthommy.app.data.model.AvailableIntegration
import com.smarthommy.app.data.model.IntegrationInfo
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

class IntegrationsViewModel(private val repo: IntegrationsRepository) : ViewModel() {
    val state = repo.state
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()
    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    init {
        viewModelScope.launch { repo.refresh() }
    }

    fun refresh() = viewModelScope.launch {
        _refreshing.value = true
        repo.refresh()
        _refreshing.value = false
    }

    fun sync(id: String) = viewModelScope.launch {
        _messages.emit(repo.sync(id) ?: "Synced")
    }

    fun disconnect(id: String) = viewModelScope.launch {
        repo.disconnect(id)?.let { _messages.emit(it) }
    }
}

@Composable
fun IntegrationsRoute(onConnect: (String) -> Unit, onMessage: suspend (String) -> Unit) {
    val vm = containerViewModel { IntegrationsViewModel(it.integrations) }
    val state by vm.state.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(vm) { vm.messages.collect { onMessage(it) } }
    IntegrationsScreen(state, refreshing, vm::refresh, onConnect, vm::sync, vm::disconnect)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntegrationsScreen(
    state: IntegrationsState,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onConnect: (String) -> Unit,
    onSync: (String) -> Unit,
    onDisconnect: (String) -> Unit,
) {
    var confirmDisconnect by remember { mutableStateOf<IntegrationInfo?>(null) }
    val connectedIds = state.connected.map { it.id }.toSet()
    val notConnected = state.available.filterNot { it.id in connectedIds }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Integrations", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                    Text("Clouds and hubs SmartHommy talks to", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                }
            }
            if (state.loading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                return@LazyColumn
            }
            state.error?.let { err ->
                item { Text(err, color = Palette.Coral, style = MaterialTheme.typography.bodyMedium) }
            }
            if (state.connected.isNotEmpty()) {
                item { SectionLabel("Connected", Modifier.padding(top = 4.dp)) }
                items(state.connected, key = { "c-" + it.id }) { info ->
                    ConnectedCard(
                        info = info,
                        busy = info.id in state.busy,
                        onSync = { onSync(info.id) },
                        onEdit = { onConnect(info.id) },
                        onDisconnect = { confirmDisconnect = info },
                    )
                }
            }
            if (notConnected.isNotEmpty()) {
                item { SectionLabel("Add", Modifier.padding(top = 10.dp)) }
                items(notConnected, key = { "a-" + it.id }) { a -> AvailableRow(a) { onConnect(a.id) } }
            }
            item {
                Text(
                    "Google Home and more integrations are coming. Each one plugs into the same device model.",
                    color = Palette.Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }

    confirmDisconnect?.let { info ->
        AlertDialog(
            onDismissRequest = { confirmDisconnect = null },
            title = { Text("Disconnect ${info.displayName}?") },
            text = { Text("Its ${info.deviceCount} devices will be removed from SmartHommy. Rooms and names you set are lost.") },
            confirmButton = {
                TextButton(onClick = { onDisconnect(info.id); confirmDisconnect = null }) { Text("Disconnect", color = Palette.Coral) }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ConnectedCard(info: IntegrationInfo, busy: Boolean, onSync: () -> Unit, onEdit: () -> Unit, onDisconnect: () -> Unit) {
    val (dot, statusText) = statusOf(info)
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Surface2),
                    contentAlignment = Alignment.Center,
                ) { Icon(AppIcons.Plug, contentDescription = null, tint = Palette.Amber, modifier = Modifier.size(22.dp)) }
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(info.displayName, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                        Spacer(Modifier.width(6.dp))
                        Text("$statusText · ${info.deviceCount} devices", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            realtimeLine(info)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextSoft) }
            info.lastSyncAt?.let { Text("Last sync ${ago(it)}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            (info.error ?: info.health?.takeIf { !it.ok }?.message)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Coral)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onSync, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Sync", maxLines = 1) }
                OutlinedButton(onClick = onEdit, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Settings", maxLines = 1) }
                OutlinedButton(onClick = onDisconnect, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Remove", color = Palette.Coral)
                }
            }
        }
    }
}

private fun statusOf(info: IntegrationInfo): Pair<Color, String> = when (info.status) {
    "connected" -> if (info.health?.ok == false) Palette.Amber to "Connected, with problems" else Palette.Teal to "Connected"
    "error" -> Palette.Coral to "Error"
    else -> Palette.Muted to info.status.replaceFirstChar { it.uppercase() }
}

private fun realtimeLine(info: IntegrationInfo): String? = when (info.health?.realtime) {
    "connected" -> "Instant updates on"
    "connecting" -> "Instant updates connecting…"
    "disconnected" -> "Instant updates unavailable, refreshing periodically" +
        (info.health.realtimeError?.let { ": $it" } ?: "")
    "disabled" -> "Instant updates off, refreshing periodically"
    // Google Cast: "Bridge “Raspberry Pi” connected"; when it isn't, the problem line below says so.
    else -> info.health?.takeIf { it.ok && it.bridgeConnected == true }?.message
}

private fun ago(iso: String): String = runCatching {
    val d = Duration.between(Instant.parse(iso), Instant.now())
    when {
        d.toMinutes() < 1 -> "just now"
        d.toMinutes() < 60 -> "${d.toMinutes()} min ago"
        d.toHours() < 24 -> "${d.toHours()} h ago"
        else -> "${d.toDays()} d ago"
    }
}.getOrDefault(iso)

@Composable
private fun AvailableRow(a: AvailableIntegration, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable(onClickLabel = "Connect ${a.displayName}", onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(a.displayName, style = MaterialTheme.typography.titleMedium)
                if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
            Icon(AppIcons.Plus, contentDescription = null, tint = Palette.Amber, modifier = Modifier.padding(start = 12.dp).size(22.dp))
        }
    }
}
