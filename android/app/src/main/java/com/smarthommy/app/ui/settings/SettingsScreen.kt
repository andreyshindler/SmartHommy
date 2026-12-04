package com.smarthommy.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
fun SettingsRoute() {
    val container = appContainer()
    val session by container.session.state.collectAsStateWithLifecycle()
    val live by container.live.status.collectAsStateWithLifecycle()
    val signedIn = session as? SessionState.LoggedIn
    SettingsScreen(
        server = signedIn?.serverUrl.orEmpty(),
        username = signedIn?.username.orEmpty(),
        live = live,
        version = BuildConfig.VERSION_NAME,
        onSignOut = { container.scope.launch { container.session.logout() } },
    )
}

@Composable
fun SettingsScreen(server: String, username: String, live: LiveStatus, version: String, onSignOut: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(bottom = 10.dp).semantics { heading() })
        SectionLabel("Account")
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
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}
