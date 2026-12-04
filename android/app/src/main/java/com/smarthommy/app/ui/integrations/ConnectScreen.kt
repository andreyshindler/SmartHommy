package com.smarthommy.app.ui.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.smarthommy.app.data.IntegrationsRepository
import com.smarthommy.app.ui.components.PasswordField
import com.smarthommy.app.ui.components.appChipBorder
import com.smarthommy.app.ui.components.appChipColors
import com.smarthommy.app.ui.components.SquareIconButton
import com.smarthommy.app.ui.containerViewModel
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectUiState(
    val title: String = "",
    val description: String = "",
    val reconnecting: Boolean = false,
    val fields: List<ConfigField> = emptyList(),
    val values: Map<String, String> = emptyMap(),
    val errors: Map<String, String> = emptyMap(),
    val submitting: Boolean = false,
    val serverError: String? = null,
    val done: Boolean = false,
    val notFound: Boolean = false,
)

class ConnectViewModel(private val repo: IntegrationsRepository, private val id: String) : ViewModel() {
    private val _ui = MutableStateFlow(ConnectUiState())
    val ui = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            if (repo.state.value.available.isEmpty()) repo.refresh()
            load()
        }
    }

    private fun load() {
        val s = repo.state.value
        val def = s.available.firstOrNull { it.id == id }
        if (def == null) {
            _ui.update { it.copy(notFound = true, serverError = s.error) }
            return
        }
        val saved = s.connected.firstOrNull { it.id == id }
        val fields = parseConfigSchema(def.configSchema)
        _ui.value = ConnectUiState(
            title = def.displayName,
            description = def.description,
            reconnecting = saved != null,
            fields = fields,
            values = initialValues(fields, saved?.config),
        )
    }

    fun set(key: String, value: String) = _ui.update { it.copy(values = it.values + (key to value), errors = it.errors - key) }

    fun submit() {
        val s = _ui.value
        if (s.submitting) return
        when (val r = buildConfig(s.fields, s.values)) {
            is FormResult.Invalid -> _ui.update { it.copy(errors = r.errors) }
            is FormResult.Valid -> viewModelScope.launch {
                _ui.update { it.copy(submitting = true, serverError = null) }
                val err = repo.connect(id, r.config)
                _ui.update { it.copy(submitting = false, serverError = err, done = err == null) }
            }
        }
    }
}

@Composable
fun ConnectRoute(integrationId: String, onBack: () -> Unit, onDone: () -> Unit) {
    val vm = containerViewModel(key = "connect-$integrationId") { ConnectViewModel(it.integrations, integrationId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onDone() }
    ConnectScreen(ui, onBack, vm::set, vm::submit)
}

@Composable
fun ConnectScreen(ui: ConnectUiState, onBack: () -> Unit, onChange: (String, String) -> Unit, onSubmit: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SquareIconButton(AppIcons.Back, "Back", onBack)
            Text(
                when {
                    ui.title.isEmpty() -> "Connect"
                    ui.reconnecting -> "${ui.title} settings"
                    else -> "Connect ${ui.title}"
                },
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 14.dp).semantics { heading() },
            )
        }
        if (ui.notFound) {
            Text(ui.serverError ?: "This integration isn't available on your server.", color = Palette.Muted)
            return@Column
        }
        if (ui.fields.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (ui.description.isNotBlank()) Text(ui.description, color = Palette.TextSoft, style = MaterialTheme.typography.bodyMedium)
        if (ui.reconnecting) {
            Text(
                "Re-enter the secret to save changes. SmartHommy never sends stored secrets back to the app.",
                color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        ui.fields.forEach { f -> FieldEditor(f, ui.values[f.key].orEmpty(), ui.errors[f.key], ui.submitting) { onChange(f.key, it) } }

        ui.serverError?.let { Text(it, color = Palette.Coral, style = MaterialTheme.typography.bodyMedium) }

        Button(
            onClick = onSubmit,
            enabled = !ui.submitting,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) {
            if (ui.submitting) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Palette.Ground)
                Text("  Checking connection…")
            } else {
                Text(if (ui.reconnecting) "Save and reconnect" else "Connect")
            }
        }
    }
}

@Composable
private fun FieldEditor(f: ConfigField, value: String, error: String?, disabled: Boolean, onChange: (String) -> Unit) {
    val label = f.title + if (f.required) "" else " (optional)"
    when (f.kind) {
        ConfigField.Kind.Secret -> PasswordField(
            value = value,
            onValueChange = onChange,
            label = label,
            enabled = !disabled,
            isError = error != null,
            supportingText = error,
            imeAction = ImeAction.Next,
            modifier = Modifier.fillMaxWidth(),
        )
        ConfigField.Kind.Text, ConfigField.Kind.Integer -> OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = true,
            enabled = !disabled,
            isError = error != null,
            supportingText = error?.let { { Text(it) } }
                ?: if (f.kind == ConfigField.Kind.Integer && f.minimum != null && f.maximum != null) {
                    { Text("${f.minimum}–${f.maximum}") }
                } else null,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (f.kind == ConfigField.Kind.Integer) KeyboardType.Number else KeyboardType.Ascii,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        ConfigField.Kind.Choice -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Palette.TextSoft)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                f.options.forEach { opt ->
                    FilterChip(
                        selected = value == opt,
                        onClick = { onChange(opt) },
                        enabled = !disabled,
                        label = { Text(opt) },
                        colors = appChipColors(),
                        border = appChipBorder(value == opt),
                        modifier = Modifier.heightIn(min = 44.dp),
                    )
                }
            }
            error?.let { Text(it, color = Palette.Coral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { error(it) }) }
        }
        ConfigField.Kind.Toggle -> {
            val checked = value.toBooleanStrictOrNull() ?: false
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .toggleable(value = checked, enabled = !disabled, role = Role.Switch) { onChange(it.toString()) },
            ) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 12.dp))
                Switch(checked = checked, onCheckedChange = null, enabled = !disabled)
            }
        }
    }
}
