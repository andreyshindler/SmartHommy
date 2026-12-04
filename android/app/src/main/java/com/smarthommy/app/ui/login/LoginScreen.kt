package com.smarthommy.app.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.session.DataStoreSessionStore
import com.smarthommy.app.data.session.SessionManager
import com.smarthommy.app.ui.components.PasswordField
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginUiState(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

class LoginViewModel(private val session: SessionManager, store: DataStoreSessionStore, notice: String?) : ViewModel() {
    private val _ui = MutableStateFlow(LoginUiState(error = notice))
    val ui = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            store.lastLogin()?.let { (server, user) ->
                _ui.update { if (it.server.isEmpty()) it.copy(server = server, username = user) else it }
            }
        }
    }

    fun server(v: String) = _ui.update { it.copy(server = v.trim(), error = null) }
    fun username(v: String) = _ui.update { it.copy(username = v.trim(), error = null) }
    fun password(v: String) = _ui.update { it.copy(password = v, error = null) }

    fun submit() {
        val s = _ui.value
        if (s.busy) return
        if (s.server.isBlank() || s.username.isBlank() || s.password.isEmpty()) {
            _ui.update { it.copy(error = "Fill in all three fields") }
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null) }
            val err = session.login(s.server, s.username, s.password)
            // On success the session state flips to LoggedIn and this screen goes away.
            _ui.update { it.copy(busy = false, error = err, password = if (err == null) "" else it.password) }
        }
    }
}

@Composable
fun LoginRoute(notice: String?) {
    val vm = containerViewModel(key = "login") { LoginViewModel(it.session, it.sessionStore, notice) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    LoginScreen(ui, vm::server, vm::username, vm::password, vm::submit)
}

@Composable
fun LoginScreen(
    ui: LoginUiState,
    onServer: (String) -> Unit,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Amber),
            contentAlignment = Alignment.Center,
        ) { Icon(AppIcons.Home, contentDescription = null, tint = Palette.Ground, modifier = Modifier.size(28.dp)) }
        Text("SmartHommy", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
        Text("Sign in to the server running on your VPS.", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)

        OutlinedTextField(
            value = ui.server,
            onValueChange = onServer,
            label = { Text("Server address") },
            placeholder = { Text("https://home.example.com") },
            singleLine = true,
            enabled = !ui.busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
        OutlinedTextField(
            value = ui.username,
            onValueChange = onUsername,
            label = { Text("Username") },
            singleLine = true,
            enabled = !ui.busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        PasswordField(
            value = ui.password,
            onValueChange = onPassword,
            label = "Password",
            enabled = !ui.busy,
            imeAction = ImeAction.Go,
            onSubmit = onSubmit,
            modifier = Modifier.fillMaxWidth(),
        )
        ui.error?.let { Text(it, color = Palette.Coral, style = MaterialTheme.typography.bodyMedium) }
        Button(onClick = onSubmit, enabled = !ui.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(top = 4.dp)) {
            if (ui.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Palette.Ground) else Text("Sign in")
        }
    }
}
