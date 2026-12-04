package com.smarthommy.app.ui.google

import android.content.ClipData
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.data.GoogleState
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.GoogleStatus
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.model.Scene
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun GoogleRoute(onBack: () -> Unit, onMessage: suspend (String) -> Unit) {
    val container = appContainer()
    val google by container.google.state.collectAsStateWithLifecycle()
    val home by container.home.state.collectAsStateWithLifecycle()
    val automations by container.automations.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    LaunchedEffect(Unit) {
        launch { container.google.refresh() }
        if (!automations.loaded) launch { container.automations.refresh() }
        if (home.devices.isEmpty()) launch { container.home.refresh() }
    }
    GoogleScreen(
        state = google,
        devices = home.devices,
        rooms = home.rooms,
        scenes = automations.scenes,
        now = Instant.now(),
        zone = ZoneId.systemDefault(),
        onBack = onBack,
        onRetry = { scope.launch { container.google.refresh() } },
        onCopy = { label, text ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text)))
                onMessage("$label copied")
            }
        },
        onDeviceVisible = { id, visible -> scope.launch { container.google.setDeviceVisible(id, visible)?.let { onMessage(it) } } },
        onSceneVisible = { id, visible -> scope.launch { container.google.setSceneVisible(id, visible)?.let { onMessage(it) } } },
        onSync = { scope.launch { onMessage(container.google.sync()) } },
        onUnlink = { scope.launch { onMessage(container.google.unlink()) } },
    )
}

/** One line for the Settings row. */
fun GoogleState.summary(): String = when {
    status == null -> if (loading) "…" else "Unavailable"
    status.linked -> "Linked"
    status.configured -> "Not linked"
    else -> "Set up"
}

@Composable
fun GoogleScreen(
    state: GoogleState,
    devices: List<Device>,
    rooms: List<Room>,
    scenes: List<Scene>,
    now: Instant,
    zone: ZoneId,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onDeviceVisible: (String, Boolean) -> Unit,
    onSceneVisible: (String, Boolean) -> Unit,
    onSync: () -> Unit,
    onUnlink: () -> Unit,
) {
    var confirmUnlink by remember { mutableStateOf(false) }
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
                "Google Assistant",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 14.dp).semantics { heading() },
            )
        }
        val status = state.status
        if (status == null) {
            if (state.loading) {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                Text(state.error ?: "Couldn't load", color = Palette.Muted)
                OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
            }
            return@Column
        }

        StatusCard(status, state.syncing, now, zone, onSync = onSync, onUnlink = { confirmUnlink = true })

        if (!status.linked) {
            SectionLabel(if (status.configured) "Link with Google" else "Set up", Modifier.padding(top = 12.dp))
            SetupSteps(status, onCopy)
        }

        if (status.configured) {
            Visibility(status, devices, rooms, scenes, onDeviceVisible, onSceneVisible)
        }
    }
    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("Unlink Google?") },
            text = { Text("Google Assistant and the Google Home app stop controlling your devices. You can link again from the Google Home app.") },
            confirmButton = { TextButton(onClick = { confirmUnlink = false; onUnlink() }) { Text("Unlink", color = Palette.Coral) } },
            dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") } },
        )
    }
}

private val dayMonth = DateTimeFormatter.ofPattern("d MMM")
private val hm = DateTimeFormatter.ofPattern("HH:mm")

/** "today at 18:20", "yesterday at 07:02", "2 Dec at 09:15". */
internal fun whenText(iso: String?, now: Instant, zone: ZoneId): String? {
    val at = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    val local = at.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val day = when (local.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> local.format(dayMonth)
    }
    return "$day at ${local.format(hm)}"
}

internal fun statusLine(status: GoogleStatus, now: Instant, zone: ZoneId): String = when {
    status.linked -> listOfNotNull(
        whenText(status.linkedAt, now, zone)?.let { "Linked $it" },
        whenText(status.lastUsedAt, now, zone)?.let { "last used $it" },
    ).joinToString(" · ").ifEmpty { "Linked" }
    status.configured -> "Your server is ready. Finish in the Google Home app."
    else -> "Google's settings aren't in your server's .env yet."
}

@Composable
private fun StatusCard(status: GoogleStatus, syncing: Boolean, now: Instant, zone: ZoneId, onSync: () -> Unit, onUnlink: () -> Unit) {
    val (title, tint) = when {
        status.linked -> "Linked to Google" to Palette.Teal
        status.configured -> "Ready to link" to Palette.Amber
        else -> "Not set up" to Palette.Muted
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).background(tint.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Mic, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                }
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(statusLine(status, now, zone), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                }
            }
            if (status.configured) {
                HorizontalDivider(color = Palette.Border)
                Feature("Instant updates", status.reportState, if (status.reportState) "Google Home shows changes as they happen" else "Add a HomeGraph service-account key on the server")
                Feature("Unlock by voice", status.unlockByVoice, if (status.unlockByVoice) "Google asks for your PIN first" else "Google can lock, but not unlock")
            }
            if (status.linked) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onSync, enabled = !syncing, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        if (syncing) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(AppIcons.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Text("  Sync now")
                    }
                    OutlinedButton(onClick = onUnlink, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Unlink", color = Palette.Coral)
                    }
                }
            }
        }
    }
}

@Composable
private fun Feature(label: String, on: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        Text(if (on) "On" else "Off", color = if (on) Palette.Teal else Palette.Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun SetupSteps(status: GoogleStatus, onCopy: (String, String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            var n = 1
            if (!status.configured) {
                Step(n++) {
                    Text(
                        "On your server, run npm run gen-secrets and put GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET and your Google Cloud project's GOOGLE_PROJECT_ID in deploy/.env. Restart SmartHommy.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Step(n++) {
                Text(
                    "In the Google Home Developer Console, add a cloud-to-cloud integration with the same client ID and secret, and these addresses:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                UrlRow("Fulfillment URL", status.fulfillmentUrl, onCopy)
                UrlRow("Authorization URL", status.authorizeUrl, onCopy)
                UrlRow("Token URL", status.tokenUrl, onCopy)
            }
            Step(n) {
                Text(
                    "In the Google Home app, tap + → Set up device → Works with Google, pick your [test] integration and sign in with your SmartHommy username and password.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                "The full guide, including instant updates and unlocking by voice, is in backend/README.md under “Google Assistant”.",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Muted,
            )
        }
    }
}

@Composable
private fun Step(n: Int, content: @Composable () -> Unit) {
    Row {
        Box(Modifier.size(26.dp).background(Palette.Track, CircleShape), contentAlignment = Alignment.Center) {
            Text("$n", style = MaterialTheme.typography.labelMedium, color = Palette.Amber)
        }
        Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun UrlRow(label: String, url: String, onCopy: (String, String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Palette.Ground, MaterialTheme.shapes.medium).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
            SelectionContainer {
                Text(url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Palette.TextSoft)
            }
        }
        IconButton(onClick = { onCopy(label, url) }) {
            Icon(AppIcons.Copy, contentDescription = "Copy $label", tint = Palette.Amber, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Visibility(
    status: GoogleStatus,
    devices: List<Device>,
    rooms: List<Room>,
    scenes: List<Scene>,
    onDeviceVisible: (String, Boolean) -> Unit,
    onSceneVisible: (String, Boolean) -> Unit,
) {
    val unsupported = status.unsupportedDeviceIds.toSet()
    val hidden = status.hiddenDeviceIds.toSet()
    val hiddenScenes = status.hiddenSceneIds.toSet()
    val roomOrder = rooms.mapIndexed { i, r -> r.id to i }.toMap()
    val roomName = rooms.associate { it.id to it.name }
    val sorted = devices.sortedWith(compareBy({ d -> d.roomId?.let { roomOrder[it] } ?: Int.MAX_VALUE }, { it.name.lowercase() }))
    val shownDevices = devices.count { it.id !in unsupported && it.id !in hidden }
    val shownScenes = scenes.count { it.id !in hiddenScenes }

    SectionLabel("What Google sees", Modifier.padding(top = 12.dp))
    Text(
        visibilitySummary(shownDevices, devices.count { it.id !in unsupported }, shownScenes),
        style = MaterialTheme.typography.bodySmall,
        color = Palette.Muted,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    if (sorted.isNotEmpty()) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                sorted.forEachIndexed { i, d ->
                    if (i > 0) HorizontalDivider(color = Palette.Border)
                    val supported = d.id !in unsupported
                    VisibilityRow(
                        icon = AppIcons.forKind(d.kind),
                        name = d.name,
                        detail = if (supported) d.roomId?.let { roomName[it] } ?: "No room" else "Google can't control this kind of device",
                        checked = supported && d.id !in hidden,
                        enabled = supported,
                        onChange = { onDeviceVisible(d.id, it) },
                    )
                }
            }
        }
    }
    if (scenes.isNotEmpty()) {
        SectionLabel("Scenes", Modifier.padding(top = 8.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                scenes.forEachIndexed { i, s ->
                    if (i > 0) HorizontalDivider(color = Palette.Border)
                    VisibilityRow(
                        icon = AppIcons.forScene(s.icon),
                        name = s.name,
                        detail = "“Hey Google, activate ${s.name}”",
                        checked = s.id !in hiddenScenes,
                        enabled = true,
                        onChange = { onSceneVisible(s.id, it) },
                    )
                }
            }
        }
    }
}

internal fun visibilitySummary(shownDevices: Int, supportedDevices: Int, shownScenes: Int): String {
    val devicesText = if (supportedDevices == 0) {
        "no devices"
    } else if (shownDevices == supportedDevices) {
        "all $supportedDevices ${plural(supportedDevices, "device")}"
    } else {
        "$shownDevices of $supportedDevices ${plural(supportedDevices, "device")}"
    }
    val scenesText = if (shownScenes == 0) "no scenes" else "$shownScenes ${plural(shownScenes, "scene")}"
    return "Google can control $devicesText and $scenesText. " +
        "Turn one off and it disappears from Google Home."
}

private fun plural(n: Int, word: String) = if (n == 1) word else "${word}s"

@Composable
private fun VisibilityRow(icon: ImageVector, name: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val fg: Color = if (enabled) Palette.Text else Palette.Muted
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) Palette.TextSoft else Palette.Muted, modifier = Modifier.size(20.dp))
        Column(Modifier.padding(horizontal = 14.dp).weight(1f)) {
            Text(name, color = fg, style = MaterialTheme.typography.bodyLarge)
            Text(detail, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (enabled) Switch(checked = checked, onCheckedChange = null)
    }
}
