package com.smarthommy.app.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.Media
import com.smarthommy.app.data.model.Volume
import com.smarthommy.app.ui.components.Card
import com.smarthommy.app.ui.nowPlaying
import com.smarthommy.app.ui.theme.AppIcons
import com.smarthommy.app.ui.theme.Palette
import kotlin.math.roundToInt

/** Where an announcement typed on the device screen is. */
data class AnnounceState(val sending: Boolean = false, val error: String? = null, val sent: String? = null)

/** Announcements have to be short; the server takes up to 300 characters. */
const val ANNOUNCE_MAX = 300

@Composable
fun SpeakerControls(
    device: Device,
    accent: Color,
    announce: AnnounceState,
    onCommand: (Command) -> Unit,
    onAnnounce: (String) -> Unit,
) {
    val media = device.cap<Media>()
    val volume = device.cap<Volume>()

    if (media != null) NowPlaying(media.state, accent, enabled = device.online, onCommand)
    if (volume != null) VolumeControl(volume.state, accent, enabled = device.online, onCommand)
    if (device.isSpeaker) AnnounceCard(announce, accent, enabled = device.online, onAnnounce)
}

@Composable
private fun NowPlaying(state: Media.State, accent: Color, enabled: Boolean, onCommand: (Command) -> Unit) {
    val playing = state.status == "playing" || state.status == "buffering"
    val idle = state.status == "idle"
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when (state.status) {
                        "playing" -> "Playing"
                        "paused" -> "Paused"
                        "buffering" -> "Loading…"
                        else -> "Nothing playing"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Muted,
                )
                Text(
                    state.nowPlaying() ?: "Start something from the Google Home app, a Cast button or by voice.",
                    style = if (idle) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                    color = if (idle) Palette.TextSoft else Palette.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!idle && state.title != null && state.app != null) {
                    Text("on ${state.app}", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
                }
            }
            if (!idle) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onCommand(Command.MediaAction(if (playing) "pause" else "play")) },
                        enabled = enabled,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Palette.Ground),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(if (playing) AppIcons.Pause else AppIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (playing) "Pause" else "Play")
                    }
                    OutlinedButton(
                        onClick = { onCommand(Command.MediaAction("stop")) },
                        enabled = enabled,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(AppIcons.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Stop")
                    }
                }
            }
        }
    }
}

@Composable
private fun VolumeControl(state: Volume.State, accent: Color, enabled: Boolean, onCommand: (Command) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Volume", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(if (state.muted) "Muted" else "${state.level}%", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            IconButton(onClick = { onCommand(Command.SetVolume(muted = !state.muted)) }, enabled = enabled) {
                Icon(
                    if (state.muted) AppIcons.VolumeOff else AppIcons.VolumeOn,
                    contentDescription = if (state.muted) "Unmute" else "Mute",
                    tint = if (state.muted) Palette.Coral else Palette.TextSoft,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        CommitSlider(
            value = state.level.toFloat(),
            range = 0f..100f,
            accent = if (state.muted) Palette.Muted else accent,
            description = "Volume",
            onCommit = { onCommand(Command.SetVolume(level = it.roundToInt())) },
        )
    }
}

@Composable
private fun AnnounceCard(state: AnnounceState, accent: Color, enabled: Boolean, onAnnounce: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.sent) { if (state.sent != null && state.sent == text.trim()) text = "" }
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Announce", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(ANNOUNCE_MAX) },
                placeholder = { Text("Dinner's ready") },
                enabled = enabled && !state.sending,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onAnnounce(text) },
                enabled = enabled && !state.sending && text.isNotBlank(),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Palette.Ground),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(AppIcons.VolumeOn, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.sending) "Speaking…" else "Speak")
            }
            when {
                state.error != null -> Text(state.error, color = Palette.Coral, style = MaterialTheme.typography.bodySmall)
                state.sent != null -> Text("Said “${state.sent}”", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                else -> Text(
                    "Stops whatever is playing, then puts the volume back.",
                    color = Palette.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
