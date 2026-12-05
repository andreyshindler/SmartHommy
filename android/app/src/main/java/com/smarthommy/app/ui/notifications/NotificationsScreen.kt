package com.smarthommy.app.ui.notifications

import android.Manifest
import android.content.Intent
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smarthommy.app.data.PushState
import com.smarthommy.app.data.model.PushDevice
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
fun NotificationsRoute(onBack: () -> Unit, onMessage: suspend (String) -> Unit) {
    val container = appContainer()
    val state by container.push.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asked = true
        scope.launch { container.push.permissionChanged() }
    }
    LaunchedEffect(Unit) { container.push.refresh() }
    // Back from the system settings: notifications may have been turned on or off there.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { container.push.permissionChanged() } }
    NotificationsScreen(
        state = state,
        canAsk = Build.VERSION.SDK_INT >= 33 && !asked,
        now = Instant.now(),
        zone = ZoneId.systemDefault(),
        onBack = onBack,
        onAllow = {
            if (Build.VERSION.SDK_INT >= 33 && !asked) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        },
        onTest = { scope.launch { onMessage(container.push.sendTest()) } },
        onRemove = { id -> scope.launch { container.push.remove(id)?.let { onMessage(it) } } },
    )
}

/** One line for the Settings row. */
fun PushState.summary(): String = when {
    status == null -> if (loading) "…" else "Unavailable"
    !status.configured -> "Set up"
    on -> "On"
    else -> "Off"
}

@Composable
fun NotificationsScreen(
    state: PushState,
    canAsk: Boolean,
    now: Instant,
    zone: ZoneId,
    onBack: () -> Unit,
    onAllow: () -> Unit,
    onTest: () -> Unit,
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
            Text("Notifications", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
        }
        val status = state.status
        if (status == null) {
            if (state.loading) {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                Text(state.error ?: "Couldn't load", color = Palette.Muted)
            }
            return@Column
        }

        val (title, line, tint) = when {
            !status.configured -> Triple("Not set up", "Firebase settings aren't in your server's .env yet.", Palette.Muted)
            !state.allowed -> Triple("Off on this phone", "Allow notifications so your automations can reach you.", Palette.Amber)
            state.on -> Triple("On for this phone", "Automations with a Notify step reach this phone.", Palette.Teal)
            else -> Triple("Turning on…", state.error ?: "Registering this phone with your server.", Palette.Amber)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).background(tint.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(AppIcons.Bell, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.padding(start = 14.dp).weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                    }
                }
                if (status.configured && !state.allowed) {
                    Button(
                        onClick = onAllow,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Amber, contentColor = Palette.Ground),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(if (canAsk) "Allow notifications" else "Open notification settings") }
                }
                if (state.on) {
                    OutlinedButton(onClick = onTest, enabled = !state.testing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        if (state.testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Send a test")
                    }
                }
            }
        }

        if (!status.configured) {
            SectionLabel("Set up", Modifier.padding(top = 12.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "1. In the Firebase console, add an Android app named com.smarthommy.app to your Google Cloud project and download google-services.json.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("2. On your server, set FIREBASE_CONFIG_JSON to it (base64) in deploy/.env.", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "3. Give your service account the Firebase Cloud Messaging API Admin role, then restart SmartHommy.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "You don't need to reinstall the app. The full guide is in backend/README.md under “Push notifications”.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Muted,
                    )
                }
            }
            return@Column
        }

        SectionLabel("Phones", Modifier.padding(top = 12.dp))
        if (status.devices.isEmpty()) {
            Text("No phone gets notifications yet.", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 4.dp)) {
                    status.devices.forEachIndexed { i, phone ->
                        if (i > 0) HorizontalDivider(color = Palette.Border, modifier = Modifier.padding(end = 12.dp))
                        PhoneRow(phone, thisPhone = phone.id == state.thisPhoneId, now, zone) { removing = phone.id }
                    }
                }
            }
            Text(
                "Every phone here gets every notification. A phone that uninstalls the app drops off by itself.",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Muted,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
    removing?.let { id ->
        val name = state.status?.devices?.firstOrNull { it.id == id }?.name ?: "this phone"
        ConfirmDelete("Stop notifications to $name?", "It gets them again if it opens SmartHommy with notifications allowed.", onConfirm = { onRemove(id) }) {
            removing = null
        }
    }
}

@Composable
private fun PhoneRow(phone: PushDevice, thisPhone: Boolean, now: Instant, zone: ZoneId, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(phone.name + if (thisPhone) " · this phone" else "", style = MaterialTheme.typography.bodyLarge)
            whenText(phone.lastSeenAt, now, zone)?.let {
                Text("Last opened SmartHommy $it", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
        }
        if (!thisPhone) {
            IconButton(onClick = onRemove) {
                Icon(AppIcons.Trash, contentDescription = "Stop notifications to ${phone.name}", tint = Palette.Muted, modifier = Modifier.size(20.dp))
            }
        }
    }
}
