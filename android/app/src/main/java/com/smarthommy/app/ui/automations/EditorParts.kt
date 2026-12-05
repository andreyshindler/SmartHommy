package com.smarthommy.app.ui.automations

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.smarthommy.app.data.model.Brightness
import com.smarthommy.app.data.model.ColorTemperature
import com.smarthommy.app.data.model.Days
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.DeviceCommand
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.Volume
import com.smarthommy.app.data.model.snap
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.components.appChipBorder
import com.smarthommy.app.ui.components.appChipColors
import com.smarthommy.app.ui.device.ColourSwatches
import com.smarthommy.app.ui.device.CommitSlider
import com.smarthommy.app.ui.device.Segmented
import com.smarthommy.app.ui.pretty
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** Section heading inside an editor, coloured like the WHEN / THEN labels on the cards. */
@Composable
fun EditorSection(label: String, color: Color, hint: String? = null) {
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        if (hint != null) Text(hint, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

/** A card holding one trigger, condition or action, with an optional remove button. */
@Composable
fun ItemCard(title: String, onRemove: (() -> Unit)?, removeLabel: String = "Remove", content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), radius = 18.dp) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 44.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (onRemove != null) {
                    IconButton(onClick = onRemove) {
                        Icon(AppIcons.Close, contentDescription = "$removeLabel: $title", tint = Palette.Muted, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

/** Row of outlined "+ Something" buttons for adding items. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddButtons(vararg options: Pair<String, (() -> Unit)?>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (label, onClick) ->
            OutlinedButton(onClick = { onClick?.invoke() }, enabled = onClick != null, modifier = Modifier.heightIn(min = 44.dp)) {
                Text("+ $label")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Chips(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(value) },
                label = { Text(label) },
                shape = RoundedCornerShape(19.dp),
                modifier = Modifier.heightIn(min = 44.dp),
                colors = appChipColors(),
                border = appChipBorder(isSelected),
            )
        }
    }
}

/** Seven round day toggles, Monday first. Nothing selected means every day. */
@Composable
fun DaysPicker(days: Days?, onChange: (Days?) -> Unit) {
    val set = days.orEmpty().toSet()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            WeekDays.forEach { (n, label) ->
                val on = n in set
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (on) Palette.Amber else Palette.Surface2)
                        .border(1.dp, if (on) Palette.Amber else Palette.Border, CircleShape)
                        .clickable(role = Role.Checkbox) {
                            val next = if (on) set - n else set + n
                            onChange(if (next.isEmpty() || next.size == 7) null else next.sorted())
                        }
                        .semantics {
                            contentDescription = label
                            selected = on
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label.take(1), color = if (on) Palette.Ground else Palette.TextSoft, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Text(describeDays(days).replaceFirstChar { it.uppercase() }, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

/** "Label   [−] value [+]". */
@Composable
fun Stepper(label: String, value: String, onMinus: (() -> Unit)?, onPlus: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        StepButton(AppIcons.Minus, "Less", onMinus)
        Text(value, style = MaterialTheme.typography.titleSmall, modifier = Modifier.widthIn(min = 84.dp).padding(horizontal = 4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        StepButton(AppIcons.Plus, "More", onPlus)
    }
}

@Composable
private fun StepButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: (() -> Unit)?) {
    IconButton(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = Modifier.size(44.dp).border(1.dp, Palette.Border, CircleShape),
    ) {
        Icon(icon, contentDescription = description, tint = if (onClick != null) Palette.Text else Palette.Track, modifier = Modifier.size(18.dp))
    }
}

/** A value that opens a picker when tapped, like "Time  07:00 ›". */
@Composable
fun PickerRow(label: String, value: String, onClick: () -> Unit, valueColor: Color = Palette.Amber) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.Surface2)
            .clickable(role = Role.Button, onClickLabel = "Change $label", onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), color = Palette.TextSoft)
        Text(value, color = valueColor, style = MaterialTheme.typography.titleSmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeField(label: String, hm: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PickerRow(label, hm, onClick = { open = true })
    if (open) {
        val (h, m) = hm.split(":").map { it.toIntOrNull() ?: 0 }.let { it.getOrElse(0) { 7 } to it.getOrElse(1) { 0 } }
        val state = rememberTimePickerState(initialHour = h, initialMinute = m, is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    onChange("%02d:%02d".format(state.hour, state.minute))
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            text = {
                TimePicker(
                    state = state,
                    colors = TimePickerDefaults.colors(
                        clockDialColor = Palette.Surface2,
                        selectorColor = Palette.Amber,
                        timeSelectorSelectedContainerColor = Palette.Amber,
                        timeSelectorSelectedContentColor = Palette.Ground,
                    ),
                )
            },
        )
    }
}

/** Lists [devices] to choose from. */
@Composable
fun DevicePickerDialog(title: String, devices: List<Device>, onPick: (Device) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (devices.isEmpty()) {
                Text("No devices can do this yet. Connect an integration first.", color = Palette.Muted)
            } else {
                LazyColumn {
                    items(devices, key = { it.id }) { d ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { onPick(d) }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.forKind(d.kind), contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(20.dp))
                            Text(d.name, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Capabilities a scene or automation can set, in the order they are offered. */
private val SettableCapabilities = listOf(
    "OnOff" to "Power",
    "Brightness" to "Brightness",
    "ColorTemperature" to "White",
    "ColorRgb" to "Colour",
    "Thermostat" to "Heating",
    "OpenClose" to "Position",
    "Lock" to "Lock",
    "Volume" to "Volume",
    "Media" to "Playback",
)

fun Device.settableCapabilities(): List<Pair<String, String>> =
    SettableCapabilities.filter { (type, _) -> capabilities.any { it.type == type } }

fun command(capability: String, vararg params: Pair<String, Any>) = DeviceCommand(
    capability,
    buildJsonObject {
        params.forEach { (k, v) ->
            when (v) {
                is Boolean -> put(k, v)
                is Int -> put(k, v)
                is Double -> put(k, v)
                else -> put(k, v.toString())
            }
        }
    },
)

/** A sensible first command for a capability, starting from the device's current state. */
fun Device.defaultCommand(capability: String): DeviceCommand = when (capability) {
    "OnOff" -> command("OnOff", "on" to true)
    "Brightness" -> command("Brightness", "brightness" to (cap<Brightness>()?.state?.brightness ?: 50))
    "ColorTemperature" -> command("ColorTemperature", "kelvin" to (cap<ColorTemperature>()?.state?.kelvin ?: 3000))
    "ColorRgb" -> command("ColorRgb", "hex" to "#F7B538")
    "Thermostat" -> {
        val t = cap<Thermostat>()
        val mode = t?.state?.mode?.takeIf { it != "off" } ?: t?.modes?.firstOrNull { it != "off" } ?: "heat"
        command("Thermostat", "mode" to mode, "target" to (t?.state?.target ?: 21.0))
    }
    "OpenClose" -> command("OpenClose", "percent" to 100)
    "Lock" -> command("Lock", "locked" to true)
    "Volume" -> command("Volume", "level" to (cap<Volume>()?.state?.level ?: 30))
    "Media" -> command("Media", "action" to "pause")
    else -> command(capability)
}

/** The first thing a new device action does: switch on if it can, otherwise its first setting. */
fun Device.firstCommand(): DeviceCommand? = settableCapabilities().firstOrNull()?.first?.let(::defaultCommand)

/** Chooses which setting to change and its value. */
@Composable
fun DeviceCommandEditor(device: Device?, cmd: DeviceCommand, onChange: (DeviceCommand) -> Unit) {
    if (device == null) {
        Text("This device was removed. Choose another or remove this step.", color = Palette.Coral, style = MaterialTheme.typography.bodySmall)
        return
    }
    val options = device.settableCapabilities()
    if (options.size > 1) Chips(options, cmd.capability) { if (it != cmd.capability) onChange(device.defaultCommand(it)) }
    when (cmd.capability) {
        "OnOff" -> Segmented(
            listOf("true" to "Turn on", "false" to "Turn off"),
            (cmd.bool("on") ?: true).toString(),
            Palette.Amber,
        ) { onChange(command("OnOff", "on" to (it == "true"))) }
        "Brightness" -> LabelledSlider("Brightness", cmd.int("brightness") ?: 50, 1..100, "%") {
            onChange(command("Brightness", "brightness" to it))
        }
        "ColorTemperature" -> {
            val range = device.cap<ColorTemperature>()?.range
            LabelledSlider("White", cmd.int("kelvin") ?: 3000, (range?.min ?: 2700)..(range?.max ?: 6500), " K", step = 100) {
                onChange(command("ColorTemperature", "kelvin" to it))
            }
        }
        "ColorRgb" -> ColourSwatches(cmd.string("hex"), Palette.Amber) { onChange(command("ColorRgb", "hex" to it)) }
        "Thermostat" -> ThermostatEditor(device.cap<Thermostat>(), cmd, onChange)
        "OpenClose" -> LabelledSlider("Open", cmd.int("percent") ?: 100, 0..100, "%") {
            onChange(command("OpenClose", "percent" to it))
        }
        "Lock" -> Segmented(
            listOf("true" to "Lock", "false" to "Unlock"),
            (cmd.bool("locked") ?: true).toString(),
            Palette.Amber,
        ) { onChange(command("Lock", "locked" to (it == "true"))) }
        "Volume" -> LabelledSlider("Volume", cmd.int("level") ?: 30, 0..100, "%", step = 5) {
            onChange(command("Volume", "level" to it))
        }
        "Media" -> Segmented(
            listOf("play" to "Resume", "pause" to "Pause", "stop" to "Stop"),
            cmd.string("action") ?: "pause",
            Palette.Amber,
        ) { onChange(command("Media", "action" to it)) }
    }
}

@Composable
private fun ThermostatEditor(cap: Thermostat?, cmd: DeviceCommand, onChange: (DeviceCommand) -> Unit) {
    val modes = cap?.modes ?: listOf("heat", "off")
    val mode = cmd.string("mode") ?: modes.first()
    val target = cmd.double("target") ?: cap?.state?.target ?: 21.0
    val range = cap?.range ?: Thermostat.Range(5.0, 35.0, 0.5)
    fun emit(m: String, t: Double) = onChange(if (m == "off") command("Thermostat", "mode" to m) else command("Thermostat", "mode" to m, "target" to t))
    Segmented(modes.map { it to it.replaceFirstChar { c -> c.uppercase() } }, mode, Palette.Amber) { emit(it, target) }
    if (mode != "off") {
        Stepper(
            "Set to",
            "${target.pretty()}°",
            onMinus = (target - range.step).takeIf { it >= range.min }?.let { { emit(mode, range.snap(it)) } },
            onPlus = (target + range.step).takeIf { it <= range.max }?.let { { emit(mode, range.snap(it)) } },
        )
    }
}

@Composable
fun LabelledSlider(label: String, value: Int, range: IntRange, unit: String, step: Int = 1, onChange: (Int) -> Unit) {
    var shown by remember(value) { mutableStateOf(value) }
    Column {
        Row {
            Text(label, color = Palette.TextSoft, modifier = Modifier.weight(1f))
            Text("$shown$unit", style = MaterialTheme.typography.titleSmall)
        }
        CommitSlider(
            value = value.toFloat(),
            range = range.first.toFloat()..range.last.toFloat(),
            accent = Palette.Amber,
            description = label,
            onCommit = { v ->
                val snapped = ((v / step).roundToInt() * step).coerceIn(range)
                shown = snapped
                onChange(snapped)
            },
        )
    }
}

/** Typical numbers to start from when a numeric attribute is picked. */
private fun startValue(attribute: String): Double = when (attribute) {
    "temperature", "ambient" -> 25.0
    "target" -> 21.0
    "humidity" -> 60.0
    "brightness", "position" -> 50.0
    "kelvin" -> 4000.0
    "power" -> 100.0
    "pm25" -> 35.0
    "battery" -> 20.0
    else -> 0.0
}

data class Match(val deviceId: String, val attribute: String, val op: String, val value: JsonPrimitive)

/** A device's attributes that make sense to react to, with a default comparison for each. */
fun defaultMatch(device: Device, attribute: AttributeInfo): Match = when (attribute.kind) {
    AttributeInfo.Kind.Bool -> Match(device.id, attribute.key, "eq", JsonPrimitive(true))
    AttributeInfo.Kind.Number -> Match(device.id, attribute.key, "gt", JsonPrimitive(startValue(attribute.key)))
    AttributeInfo.Kind.Choice -> Match(device.id, attribute.key, "eq", JsonPrimitive(attribute.choices.firstOrNull() ?: ""))
}

/** First attribute worth reacting to: a sensor reading if it has one, otherwise its state. */
fun Device.defaultMatch(): Match = attributes().let { attrs ->
    val sensor = attrs.firstOrNull { it.key in setOf("motion", "contact", "temperature", "humidity") }
    defaultMatch(this, sensor ?: attrs.first())
}

/** Device + attribute + comparison editor for device triggers and state conditions. */
@Composable
fun MatchEditor(match: Match, devices: List<Device>, eventWording: Boolean, onChange: (Match) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val device = devices.firstOrNull { it.id == match.deviceId }
    PickerRow("Device", device?.name ?: "Choose…", onClick = { picking = true }, valueColor = if (device == null) Palette.Coral else Palette.Amber)
    if (picking) {
        DevicePickerDialog("Choose a device", devices, onPick = { d -> picking = false; onChange(d.defaultMatch()) }, onDismiss = { picking = false })
    }
    if (device == null) return
    val attrs = device.attributes()
    val info = attrs.firstOrNull { it.key == match.attribute }
    if (attrs.size > 1) Chips(attrs.map { it.key to it.label }, match.attribute) { key ->
        if (key != match.attribute) onChange(defaultMatch(device, attrs.first { it.key == key }))
    }
    when (info?.kind) {
        AttributeInfo.Kind.Bool -> {
            val wanted = (match.value.content == "true") == (match.op != "ne")
            val labels = if (eventWording) info.phrases.take(2) else info.phrases.drop(2)
            Segmented(
                listOf("true" to labels[0].replaceFirstChar { it.uppercase() }, "false" to labels[1].replaceFirstChar { it.uppercase() }),
                wanted.toString(),
                Palette.Blue,
            ) { onChange(match.copy(op = "eq", value = JsonPrimitive(it == "true"))) }
        }
        AttributeInfo.Kind.Number -> {
            Segmented(listOf("gt" to "Above", "lt" to "Below", "eq" to "Exactly"), match.op, Palette.Blue) { onChange(match.copy(op = it)) }
            NumberField(info.label + info.unit.trim().let { if (it.isEmpty()) "" else " ($it)" }, match.value.doubleOrNull ?: 0.0) {
                onChange(match.copy(value = JsonPrimitive(it)))
            }
        }
        AttributeInfo.Kind.Choice -> Chips(info.choices.map { it to it.replaceFirstChar { c -> c.uppercase() } }, match.value.content) {
            onChange(match.copy(op = "eq", value = JsonPrimitive(it)))
        }
        null -> Text("${match.attribute} isn't available on this device any more.", color = Palette.Coral, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun NumberField(label: String, value: Double, onChange: (Double) -> Unit) {
    var text by remember { mutableStateOf(value.pretty()) }
    LaunchedEffect(value) { if (text.toDoubleOrNull() != value) text = value.pretty() }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t
            t.replace(',', '.').toDoubleOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        isError = text.replace(',', '.').toDoubleOrNull() == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}
