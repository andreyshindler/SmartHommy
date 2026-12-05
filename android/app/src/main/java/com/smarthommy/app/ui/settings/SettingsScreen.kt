package com.smarthommy.app.ui.settings

import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import com.smarthommy.app.data.GoogleState
import com.smarthommy.app.data.PresenceState
import com.smarthommy.app.data.PushState
import com.smarthommy.app.ui.presence.summary as presenceSummary
import com.smarthommy.app.ui.notifications.summary as pushSummary
import com.smarthommy.app.data.model.HomeSettings
import com.smarthommy.app.ui.google.summary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.BuildConfig
import com.smarthommy.app.data.network.LiveStatus
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.LiveBadge
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun SettingsRoute(
    onOpenGoogle: () -> Unit,
    onOpenRooms: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenPresence: () -> Unit,
    onOpenQuick: () -> Unit,
    onMessage: suspend (String) -> Unit,
) {
    val container = appContainer()
    val session by container.session.state.collectAsStateWithLifecycle()
    val live by container.live.status.collectAsStateWithLifecycle()
    val automations by container.automations.state.collectAsStateWithLifecycle()
    val google by container.google.state.collectAsStateWithLifecycle()
    val homeState by container.home.state.collectAsStateWithLifecycle()
    val push by container.push.state.collectAsStateWithLifecycle()
    val presence by container.presence.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        launch { container.google.refresh() }
        launch { container.push.refresh() }
        if (automations.settings == null) container.automations.refresh()
    }
    val signedIn = session as? SessionState.LoggedIn
    SettingsScreen(
        server = signedIn?.serverUrl.orEmpty(),
        username = signedIn?.username.orEmpty(),
        live = live,
        version = BuildConfig.VERSION_NAME,
        home = automations.settings,
        google = google,
        rooms = if (homeState.loading && homeState.rooms.isEmpty()) null else homeState.rooms.size,
        onOpenGoogle = onOpenGoogle,
        onOpenRooms = onOpenRooms,
        push = push,
        onOpenNotifications = onOpenNotifications,
        presence = presence,
        onOpenPresence = onOpenPresence,
        quickTiles = container.tileSlots.all().count { it != null },
        onOpenQuick = onOpenQuick,
        onTimeZone = { tz -> scope.launch { container.automations.setTimeZone(tz)?.let { onMessage(it) } } },
        onLocation = { lat, lon ->
            scope.launch {
                val failed = container.automations.setLocation(lat, lon)
                if (failed != null) {
                    onMessage(failed)
                } else if (lat != null && lon != null) {
                    // Home moved: move the circle arrive & leave watches.
                    container.presence.refresh(lat to lon)
                }
            }
        },
        onSignOut = {
            container.scope.launch {
                container.push.unregisterThisPhone()
                if (presence.enabled) container.presence.disable()
                container.session.logout()
            }
        },
    )
}

@Composable
fun SettingsScreen(
    server: String,
    username: String,
    live: LiveStatus,
    version: String,
    home: HomeSettings?,
    google: GoogleState,
    rooms: Int?,
    onOpenGoogle: () -> Unit,
    onOpenRooms: () -> Unit,
    push: PushState,
    onOpenNotifications: () -> Unit,
    presence: PresenceState,
    onOpenPresence: () -> Unit,
    quickTiles: Int,
    onOpenQuick: () -> Unit,
    onTimeZone: (String) -> Unit,
    onLocation: (Double?, Double?) -> Unit,
    onSignOut: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    var editTimeZone by remember { mutableStateOf(false) }
    var editLocation by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(bottom = 10.dp).semantics { heading() })
        SectionLabel("Home")
        Card {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Line(
                    "Rooms",
                    when (rooms) { null -> "…"; 0 -> "Add"; 1 -> "1 room"; else -> "$rooms rooms" },
                    onClick = onOpenRooms,
                    clickLabel = "Edit rooms",
                )
                HorizontalDivider(color = Palette.Border)
                Line("Time zone", home?.timeZone ?: "…", onClick = home?.let { { editTimeZone = true } })
                HorizontalDivider(color = Palette.Border)
                Line(
                    "Location",
                    when {
                        home == null -> "…"
                        home.latitude != null && home.longitude != null -> formatLocation(home.latitude, home.longitude)
                        else -> "Not set"
                    },
                    onClick = home?.let { { editLocation = true } },
                )
                HorizontalDivider(color = Palette.Border)
                Line(
                    "Widget & tiles",
                    when (quickTiles) { 0 -> "Set up"; 1 -> "1 tile"; else -> "$quickTiles tiles" },
                    onClick = onOpenQuick,
                    clickLabel = "Open widget and Quick Settings tiles",
                )
            }
        }
        Text(
            "Schedules follow this time zone. The location is used for sunrise and sunset, and as the center of home for arrive & leave.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Muted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        SectionLabel("Connected services", Modifier.padding(top = 12.dp))
        Card {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Line("Google Assistant", google.summary(), onClick = onOpenGoogle, clickLabel = "Open Google Assistant settings")
                HorizontalDivider(color = Palette.Border)
                Line("Notifications", push.pushSummary(), onClick = onOpenNotifications, clickLabel = "Open notification settings")
                HorizontalDivider(color = Palette.Border)
                Line("Arrive & leave", presence.presenceSummary(), onClick = onOpenPresence, clickLabel = "Open arrive and leave settings")
            }
        }
        SectionLabel("Account", Modifier.padding(top = 12.dp))
        Card {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Line("Server", server)
                HorizontalDivider(color = Palette.Border)
                Line("Signed in as", username)
                HorizontalDivider(color = Palette.Border)
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Live updates", modifier = Modifier.weight(1f))
                    LiveBadge(live)
                }
            }
        }
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Sign out", color = Palette.Coral)
        }
        SectionLabel("About", Modifier.padding(top = 12.dp))
        Card {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Line("Version", version)
            }
        }
    }
    if (editTimeZone && home != null) {
        TimeZoneDialog(home.timeZone, onSave = { editTimeZone = false; onTimeZone(it) }) { editTimeZone = false }
    }
    if (editLocation && home != null) {
        LocationDialog(home.latitude, home.longitude, onSave = { lat, lon -> editLocation = false; onLocation(lat, lon) }) { editLocation = false }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Sign out?") },
            text = { Text("You'll need your password to sign in again. Your home keeps running on the server.") },
            confirmButton = { TextButton(onClick = { confirm = false; onSignOut() }) { Text("Sign out", color = Palette.Coral) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Line(label: String, value: String, onClick: (() -> Unit)? = null, clickLabel: String = "Change $label") {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, color = if (onClick != null) Palette.Amber else Palette.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

fun formatLocation(lat: Double, lon: Double) = "%.2f, %.2f".format(java.util.Locale.ROOT, lat, lon)

@Composable
private fun TimeZoneDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val phone = remember { java.util.TimeZone.getDefault().id }
    var text by remember { mutableStateOf(current) }
    val valid = remember(text) { text.trim() in java.util.TimeZone.getAvailableIDs() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Time zone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Time zone") },
                    placeholder = { Text("Europe/London") },
                    singleLine = true,
                    isError = !valid,
                    supportingText = { if (!valid) Text("Use a name like Europe/London or America/New_York") },
                )
                if (phone != text.trim()) {
                    OutlinedButton(onClick = { text = phone }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("Use this phone's: $phone")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LocationDialog(lat: Double?, lon: Double?, onSave: (Double?, Double?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var latText by remember { mutableStateOf(lat?.toString().orEmpty()) }
    var lonText by remember { mutableStateOf(lon?.toString().orEmpty()) }
    val latValue = latText.replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val lonValue = lonText.replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    val canSearch = remember { Geocoder.isPresent() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Home location") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Roughly is enough: the nearest town gives sunrise and sunset to within a minute.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Muted,
                )
                if (canSearch) {
                    OutlinedTextField(
                        value = place,
                        onValueChange = { place = it; searchError = null },
                        label = { Text("Town or city") },
                        singleLine = true,
                        isError = searchError != null,
                        supportingText = searchError?.let { { Text(it) } },
                        trailingIcon = {
                            TextButton(
                                enabled = place.isNotBlank() && !searching,
                                onClick = {
                                    searching = true
                                    scope.launch {
                                        val found = findPlace(context, place.trim())
                                        searching = false
                                        if (found == null) {
                                            searchError = "Couldn't find that place"
                                        } else {
                                            latText = "%.4f".format(java.util.Locale.ROOT, found.first)
                                            lonText = "%.4f".format(java.util.Locale.ROOT, found.second)
                                        }
                                    }
                                },
                            ) { Text(if (searching) "…" else "Find") }
                        },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = latText,
                        onValueChange = { latText = it },
                        label = { Text("Latitude") },
                        singleLine = true,
                        isError = latText.isNotEmpty() && latValue == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = lonText,
                        onValueChange = { lonText = it },
                        label = { Text("Longitude") },
                        singleLine = true,
                        isError = lonText.isNotEmpty() && lonValue == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (lat != null) {
                    TextButton(onClick = { onSave(null, null) }) { Text("Remove location", color = Palette.Coral) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(latValue, lonValue) }, enabled = latValue != null && lonValue != null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Looks a place name up with the phone's geocoder; null if not found or unavailable. */
private suspend fun findPlace(context: android.content.Context, name: String): Pair<Double, Double>? {
    val geocoder = Geocoder(context)
    val address = if (Build.VERSION.SDK_INT >= 33) {
        suspendCancellableCoroutine { cont ->
            geocoder.getFromLocationName(name, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) = cont.resume(addresses.firstOrNull())
                override fun onError(errorMessage: String?) = cont.resume(null)
            })
        }
    } else {
        withContext(Dispatchers.IO) {
            @Suppress("DEPRECATION")
            runCatching { geocoder.getFromLocationName(name, 1)?.firstOrNull() }.getOrNull()
        }
    }
    return address?.let { it.latitude to it.longitude }
}
