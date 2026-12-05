package com.smarthommy.app.ui.home

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.data.HomeState
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.OnOff
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.network.LiveStatus
import com.smarthommy.app.ui.HomeViewModel
import com.smarthommy.app.ui.canToggle
import com.smarthommy.app.ui.components.LiveBadge
import com.smarthommy.app.ui.components.appChipBorder
import com.smarthommy.app.ui.components.appChipColors
import com.smarthommy.app.ui.components.PillToggle
import com.smarthommy.app.ui.components.StatTile
import com.smarthommy.app.ui.isOn
import com.smarthommy.app.ui.pretty
import com.smarthommy.app.ui.statusLine
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HomeRoute(vm: HomeViewModel, onOpenDevice: (String) -> Unit, onAddIntegration: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    HomeScreen(
        state = state,
        live = live,
        refreshing = refreshing,
        onRefresh = vm::refresh,
        onToggle = { device ->
            val cmd = if (device.cap<OnOff>() != null) {
                Command.SetOn(device.isOn() != true)
            } else {
                Command.SetThermostat(mode = if (device.isOn() == true) "off" else "heat")
            }
            vm.send(device.id, cmd)
        },
        onOpenDevice = onOpenDevice,
        onAddIntegration = onAddIntegration,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeState,
    live: LiveStatus,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onToggle: (Device) -> Unit,
    onOpenDevice: (String) -> Unit,
    onAddIntegration: () -> Unit,
    now: LocalDateTime = LocalDateTime.now(),
) {
    var roomFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val visible = state.devices.filter { roomFilter == null || it.roomId == roomFilter }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(2) }) { Header(now, live) }
            item(span = { GridItemSpan(2) }) { Summary(state) }
            if (state.offline) {
                item(span = { GridItemSpan(2) }) { OfflineBanner(asOfText(state.asOf, now, ZoneId.systemDefault()), onRetry = onRefresh) }
            }

            when {
                state.loading -> item(span = { GridItemSpan(2) }) {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                state.devices.isEmpty() -> item(span = { GridItemSpan(2) }) {
                    EmptyHome(error = state.error, onAddIntegration = onAddIntegration, onRetry = onRefresh)
                }
                else -> {
                    if (state.rooms.isNotEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            RoomChips(state.rooms, roomFilter) { roomFilter = it }
                        }
                    }
                    items(visible, key = { it.id }) { device ->
                        DeviceTile(device, onToggle = { onToggle(device) }, onOpen = { onOpenDevice(device.id) })
                    }
                    if (visible.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            Text(
                                "No devices in this room yet. Open a device and choose a room for it.",
                                color = Palette.Muted,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(now: LocalDateTime, live: LiveStatus) {
    val greeting = when (now.hour) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            Text(greeting, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        }
        LiveBadge(live)
    }
}

@Composable
private fun Summary(state: HomeState) {
    val s = state.summary
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
        StatTile("Inside", s.temperature?.let { "${it.pretty()}°" } ?: "–", Modifier.weight(1f))
        StatTile("Humidity", s.humidity?.let { "${it.pretty()}%" } ?: "–", Modifier.weight(1f))
        StatTile("Power now", s.powerWatts?.pretty() ?: "–", Modifier.weight(1f), unit = s.powerWatts?.let { "W" })
    }
}

@Composable
private fun RoomChips(rooms: List<Room>, selected: String?, onSelect: (String?) -> Unit) {
    val all = listOf<Room?>(null) + rooms
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        items(all, key = { it?.id ?: "all" }) { room ->
            val isSelected = room?.id == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(room?.id) },
                label = { Text(room?.name ?: "All") },
                shape = RoundedCornerShape(19.dp),
                modifier = Modifier.heightIn(min = 44.dp),
                colors = appChipColors(),
                border = appChipBorder(isSelected),
            )
        }
    }
}

@Composable
fun DeviceTile(device: Device, onToggle: () -> Unit, onOpen: () -> Unit) {
    val on = device.online && device.isOn() == true
    val bg = if (on) Palette.Text else Palette.Surface
    val fg = if (on) Palette.Ground else Palette.Text
    val sub = if (on) Palette.OnLight else Palette.Muted
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = bg,
        border = BorderStroke(1.dp, if (on) Palette.Text else Palette.Border),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 118.dp)
            .alpha(if (device.online) 1f else 0.6f)
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClickLabel = "Open ${device.name}", onClick = onOpen),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (on) Palette.Amber else Palette.Surface2),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.forKind(device.kind), contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.weight(1f))
                if (device.canToggle() && device.online) {
                    PillToggle(
                        on = on,
                        label = "${device.name} power",
                        onToggle = onToggle,
                        onTrack = Palette.Ground,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(device.name, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${device.statusLine()} · ${integrationLabel(device.integrationId)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

fun integrationLabel(id: String) = when (id) {
    "tuya" -> "Tuya"
    "google" -> "Google"
    else -> id.replaceFirstChar { it.uppercase() }
}

/** "as of 14:05", or with the day when it isn't today; null when never loaded. */
fun asOfText(asOf: Long?, now: LocalDateTime, zone: ZoneId): String? {
    val at = asOf?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() } ?: return null
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (at.toLocalDate()) {
        now.toLocalDate() -> "as of $time"
        now.toLocalDate().minusDays(1) -> "as of yesterday, $time"
        else -> "as of ${at.format(DateTimeFormatter.ofPattern("d MMM"))}, $time"
    }
}

@Composable
private fun OfflineBanner(asOf: String?, onRetry: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .background(Palette.Amber.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Can't reach your server", style = MaterialTheme.typography.bodyMedium, color = Palette.Amber)
            Text(
                "Showing your home " + (asOf ?: "as it was") + ". Controls work again once it's back.",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Muted,
            )
        }
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Retry", color = Palette.Amber) }
    }
}

@Composable
private fun EmptyHome(error: String?, onAddIntegration: () -> Unit, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (error != null) {
            Text(error, color = Palette.Coral, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onRetry) { Text("Try again") }
        } else {
            Text("No devices yet", style = MaterialTheme.typography.titleMedium)
            Text(
                "Connect Tuya or another integration and your devices will appear here.",
                color = Palette.Muted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onAddIntegration, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add an integration") }
        }
    }
}
