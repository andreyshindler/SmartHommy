package com.smarthommy.app.ui.device

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smarthommy.app.data.model.ColorTemperature
import com.smarthommy.app.data.model.Thermostat
import com.smarthommy.app.data.model.snap
import com.smarthommy.app.ui.pretty
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlin.math.roundToInt

/** Tall pill slider from the mockup. Drag or tap; [onCommit] fires when the finger lifts. */
@Composable
fun VerticalLevel(value: Int, tint: Color, onCommit: (Int) -> Unit, modifier: Modifier = Modifier) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: (value / 100f)
    var heightPx by remember { mutableFloatStateOf(1f) }
    fun fractionAt(y: Float) = (1f - y / heightPx).coerceIn(0.01f, 1f)

    Box(
        modifier = modifier
            .width(120.dp)
            .height(300.dp)
            .clip(RoundedCornerShape(40.dp))
            .background(Palette.Surface2)
            .border(1.dp, Palette.Border, RoundedCornerShape(40.dp))
            .pointerInput(Unit) {
                heightPx = size.height.toFloat()
                detectTapGestures { onCommit((fractionAt(it.y) * 100).roundToInt()) }
            }
            .pointerInput(Unit) {
                heightPx = size.height.toFloat()
                detectVerticalDragGestures(
                    onDragStart = { dragging = fractionAt(it.y) },
                    onVerticalDrag = { change, _ -> dragging = fractionAt(change.position.y) },
                    onDragEnd = {
                        dragging?.let { onCommit((it * 100).roundToInt()) }
                        dragging = null
                    },
                    onDragCancel = { dragging = null },
                )
            }
            .semantics {
                contentDescription = "Brightness"
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                setProgress { target ->
                    onCommit((target * 100).roundToInt().coerceIn(1, 100))
                    true
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(shown).background(tint))
        Icon(AppIcons.Bulb, contentDescription = null, tint = Palette.Ground, modifier = Modifier.padding(bottom = 18.dp).size(26.dp))
    }
}

/** Preset whites plus a fine slider. */
@Composable
fun WhiteTemperature(cap: ColorTemperature, active: Boolean, accent: Color, onCommit: (Int) -> Unit) {
    val presets = listOf("Candle" to 2700, "Warm" to 3000, "Neutral" to 4000, "Cool" to 6500)
        .map { (n, k) -> n to k.coerceIn(cap.range.min, cap.range.max) }
    val swatch = mapOf(2700 to Color(0xFFFFB86B), 3000 to Color(0xFFFFD9A0), 4000 to Color(0xFFFFF1DC), 6500 to Color(0xFFDCEBFF))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("White", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { (name, k) ->
                val selected = active && kotlin.math.abs(cap.state.kelvin - k) < 150
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Palette.Surface)
                        .border(2.dp, if (selected) accent else Palette.Border, RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button, onClickLabel = "$name white") { onCommit(k) }
                        .semantics { this.selected = selected },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(swatch[k] ?: Color.White))
                    Text(name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        CommitSlider(
            value = cap.state.kelvin.toFloat(),
            range = cap.range.min.toFloat()..cap.range.max.toFloat(),
            accent = accent,
            description = "Colour temperature",
            onCommit = { onCommit(it.roundToInt()) },
        )
    }
}

val ColorChoices = listOf(
    "Amber" to "#F7B538", "Coral" to "#FF7A59", "Pink" to "#FF6FB5", "Violet" to "#9B7BFF",
    "Blue" to "#5B9BFF", "Teal" to "#3DD6A3", "Lime" to "#B8E05A",
)

@Composable
fun ColourSwatches(current: String?, accent: Color, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Colour", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            ColorChoices.forEach { (name, hex) ->
                val selected = current.equals(hex, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(2.dp, if (selected) accent else Palette.Border, CircleShape)
                        .clickable(role = Role.Button, onClickLabel = name) { onPick(hex) }
                        .semantics {
                            contentDescription = name
                            this.selected = selected
                        }
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(Color(android.graphics.Color.parseColor(hex))),
                )
            }
        }
    }
}

/** Ring dial with −/+ buttons, as in the Climate mockup. */
@Composable
fun ThermostatDial(cap: Thermostat, accent: Color, onTarget: (Double) -> Unit) {
    val range = cap.range
    val fraction = ((cap.state.target - range.min) / (range.max - range.min)).toFloat().coerceIn(0f, 1f)
    Box(Modifier.size(260.dp, 300.dp)) {
        Canvas(Modifier.size(260.dp).align(Alignment.TopCenter)) {
            val stroke = 18.dp.toPx()
            val inset = stroke / 2 + 8.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(Palette.Surface2, 135f, 270f, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(accent, 135f, 270f * fraction, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            drawCircle(Palette.Surface, radius = size.minDimension / 2 - inset - stroke)
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.size(260.dp).align(Alignment.TopCenter),
        ) {
            Text(
                when (cap.state.mode) {
                    "off" -> "OFF"
                    "heat" -> "HEATING TO"
                    "cool" -> "COOLING TO"
                    else -> "SET TO"
                },
                style = MaterialTheme.typography.labelSmall,
                color = Palette.Muted,
            )
            Text("${cap.state.target.pretty()}°", fontSize = 56.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-2).sp)
            cap.state.ambient?.let { Text("Now ${it.pretty()}°", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        }
        // In the ring's open bottom, clear of its ends.
        Row(horizontalArrangement = Arrangement.spacedBy(72.dp), modifier = Modifier.align(Alignment.BottomCenter)) {
            RoundButton("−", "Lower temperature", Modifier) { onTarget(range.snap(cap.state.target - range.step)) }
            RoundButton("+", "Raise temperature", Modifier) { onTarget(range.snap(cap.state.target + range.step)) }
        }
    }
}

@Composable
private fun RoundButton(label: String, description: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(Palette.Surface)
            .border(1.dp, Palette.Border, CircleShape)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 24.sp) }
}

/** Segmented control (thermostat modes, open/stop/close…). */
@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String?, accent: Color, onSelect: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Border, RoundedCornerShape(18.dp))
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (isSelected) accent else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(value) }
                    .semantics { this.selected = isSelected },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (isSelected) Palette.Ground else Palette.TextSoft, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun PositionControl(percent: Int, accent: Color, onPercent: (Int) -> Unit, onAction: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row {
            Text("Position", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("$percent% open", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
        CommitSlider(
            value = percent.toFloat(),
            range = 0f..100f,
            accent = accent,
            description = "Position",
            onCommit = { onPercent(it.roundToInt()) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("open" to "Open", "stop" to "Stop", "close" to "Close").forEach { (action, label) ->
                OutlinedButton(onClick = { onAction(action) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(label) }
            }
        }
    }
}

/** Slider that follows the device's value but only sends a command when the finger lifts. */
@Composable
fun CommitSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    description: String,
    onCommit: (Float) -> Unit,
) {
    val state = remember(range) { SliderState(value, 0, range) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value) { if (!dragging) state.value = value }
    Slider(
        state = state,
        onValueChange = {
            dragging = true
            state.value = it
        },
        onValueChangeFinished = {
            dragging = false
            onCommit(state.value)
        },
        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Palette.Track),
        modifier = Modifier.semantics { contentDescription = description },
    )
}
