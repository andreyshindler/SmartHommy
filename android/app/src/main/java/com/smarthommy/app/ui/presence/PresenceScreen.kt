package com.smarthommy.app.ui.presence

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.data.PresenceRepository
import com.smarthommy.app.data.PresenceState
import com.smarthommy.app.data.model.PhonePresence
import com.smarthommy.app.ui.appContainer
import com.smarthommy.app.ui.automations.ConfirmDelete
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.SectionLabel
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.google.whenText
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

@Composable
fun PresenceRoute(onBack: () -> Unit, onMessage: suspend (String) -> Unit) {
    val container = appContainer()
    val state by container.presence.state.collectAsStateWithLifecycle()
    val automations by container.automations.state.collectAsStateWithLifecycle()
    val home = automations.settings?.let { s -> if (s.latitude != null && s.longitude != null) s.latitude to s.longitude else null }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var askedBackground by rememberSaveable { mutableStateOf(false) }
    val turnOn: () -> Unit = { scope.launch { container.presence.enable(home)?.let { onMessage(it) } } }
    val foreground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        container.presence.permissionsChanged()
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            turnOn()
        } else {
            scope.launch { onMessage("Allow precise location so SmartHommy can tell when you get home.") }
        }
    }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        askedBackground = true
        container.presence.permissionsChanged()
        scope.launch { container.presence.refresh(home) }
    }
    LaunchedEffect(Unit) {
        if (automations.settings == null) launch { container.automations.refresh() }
    }
    LaunchedEffect(home) { container.presence.refresh(home) }
    // Back from the system settings: location may have been allowed or taken away there.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { container.presence.permissionsChanged() }
    PresenceScreen(
        state = state,
        homeSet = home != null,
        settingsLoaded = automations.settings != null,
        now = Instant.now(),
        zone = ZoneId.systemDefault(),
        onBack = onBack,
        onToggle = { on ->
            when {
                !on -> scope.launch { container.presence.disable()?.let { onMessage(it) } }
                state.hasLocation || home == null -> turnOn()
                else -> foreground.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        },
        onAllowAllTheTime = {
            if (Build.VERSION.SDK_INT >= 29 && !askedBackground) {
                background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            } else {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }
        },
        onRemove = { id -> scope.launch { container.presence.remove(id)?.let { onMessage(it) } } },
    )
}

/** One line for the Settings row. */
fun PresenceState.summary(): String = when {
    working -> "On"
    enabled -> "Needs permission"
    else -> "Off"
}

/** Who's home, for the top of the phones list. */
fun anyoneHomeText(anyoneHome: Boolean?): String = when (anyoneHome) {
    null -> "No phone reports yet"
    true -> "Someone's home"
    false -> "Nobody's home"
}

@Composable
fun PresenceScreen(
    state: PresenceState,
    homeSet: Boolean,
    settingsLoaded: Boolean,
    now: Instant,
    zone: ZoneId,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onAllowAllTheTime: () -> Unit,
    onRemove: (String) -> Unit,
) {
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Text("Arrive & leave", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
        }

        val me = state.thisPhone
        val (title, line, tint) = when {
            !state.enabled -> Triple("Off on this phone", "Turn on to run automations when you get home or leave.", Palette.Muted)
            !state.hasLocation -> Triple("Location is off", "SmartHommy can't tell when you get home without it.", Palette.Amber)
            !state.hasBackgroundLocation -> Triple(
                "Needs location all the time",
                "Otherwise Android only notices while SmartHommy is open.",
                Palette.Amber,
            )
            me == null -> Triple("Checking where you are…", "This takes a minute the first time.", Palette.Amber)
            me.home -> Triple("You're home", "Leaving will count you as away.", Palette.Teal)
            else -> Triple("You're away", "Getting home will count you as home.", Palette.Blue)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).background(tint.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(AppIcons.Home, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.padding(start = 14.dp).weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    }
                }
                if (state.enabled && state.hasLocation && !state.hasBackgroundLocation) {
                    Button(
                        onClick = onAllowAllTheTime,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Amber, contentColor = Palette.Ground),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text("Allow all the time") }
                }
                HorizontalDivider(color = Palette.Border)
                val canToggle = homeSet || state.enabled
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .toggleable(value = state.enabled, enabled = canToggle, role = Role.Switch, onValueChange = onToggle),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Use this phone", color = if (canToggle) Palette.Text else Palette.Muted)
                        if (!homeSet && settingsLoaded) {
                            Text("Set your home's location in Settings first.", style = MaterialTheme.typography.bodySmall, color = Palette.Amber)
                        }
                    }
                    Switch(checked = state.enabled, onCheckedChange = null, enabled = canToggle)
                }
            }
        }

        SectionLabel("Phones", Modifier.padding(top = 12.dp))
        val status = state.status
        when {
            status == null && state.loading ->
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            status == null -> Text(state.error ?: "Couldn't load", color = Palette.Muted)
            status.phones.isEmpty() -> Text("No phone reports home or away yet.", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
            else -> {
                Text(anyoneHomeText(status.anyoneHome), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(start = 16.dp, end = 4.dp)) {
                        status.phones.forEachIndexed { i, phone ->
                            if (i > 0) HorizontalDivider(color = Palette.Border, modifier = Modifier.padding(end = 12.dp))
                            PhoneRow(phone, thisPhone = phone.id == state.phoneId, now, zone) { removing = phone.id }
                        }
                    }
                }
            }
        }
        Text(
            "Automations run when the first person gets home and when the last one leaves. " +
                "Phones only tell your server “home” or “away”, never where they are. " +
                "Home is a ${PresenceRepository.RADIUS_METERS.toInt()} m circle around your home's location.",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Muted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    removing?.let { id ->
        val name = state.status?.phones?.firstOrNull { it.id == id }?.name ?: "this phone"
        ConfirmDelete(
            "Stop counting $name?",
            "Automations won't wait for it any more. It counts again if it turns Arrive & leave back on.",
            onConfirm = { onRemove(id) },
        ) { removing = null }
    }
}

@Composable
private fun PhoneRow(phone: PhonePresence, thisPhone: Boolean, now: Instant, zone: ZoneId, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(if (phone.home) Palette.Teal else Palette.Muted, CircleShape))
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Text(phone.name + if (thisPhone) " · this phone" else "", style = MaterialTheme.typography.bodyLarge)
            val since = whenText(phone.updatedAt, now, zone)
            Text(
                (if (phone.home) "Home" else "Away") + (since?.let { " since $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Muted,
            )
        }
        if (!thisPhone) {
            IconButton(onClick = onRemove) {
                Icon(AppIcons.Trash, contentDescription = "Stop counting ${phone.name}", tint = Palette.Muted, modifier = Modifier.size(20.dp))
            }
        }
    }
}
