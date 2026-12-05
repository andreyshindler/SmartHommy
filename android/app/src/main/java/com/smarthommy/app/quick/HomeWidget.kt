package com.smarthommy.app.quick

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.smarthommy.app.MainActivity
import com.smarthommy.app.R
import com.smarthommy.app.SmartHommyApp
import com.smarthommy.app.data.HomeSnapshot
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.ui.canToggle
import com.smarthommy.app.ui.isOn
import com.smarthommy.app.ui.statusLine
import com.smarthommy.app.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Home-screen widget: favourite devices (or every switchable one) with their state, a tap switches one. */
class HomeWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val container = (context.applicationContext as SmartHommyApp).container
        val snapshot = container.quick.snapshot()
        // The widget asks the system for an update every 30 minutes; fetch fresh states then if they're old.
        val stale = snapshot == null || System.currentTimeMillis() - snapshot.savedAt > STALE_MS
        if (stale && container.session.state.value !is SessionState.LoggedOut) {
            container.scope.launch { container.quick.refresh() }
        }
        provideContent { WidgetContent(snapshot) }
    }

    companion object {
        const val STALE_MS = 15 * 60_000L
    }
}

class HomeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = HomeWidget()
}

private val DeviceKey = ActionParameters.Key<String>("deviceId")

/** A tap on a device. */
class ToggleDeviceAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[DeviceKey] ?: return
        val failed = (context.applicationContext as SmartHommyApp).container.quick.toggle(id)
        if (failed != null) withContext(Dispatchers.Main) { Toast.makeText(context, failed, Toast.LENGTH_SHORT).show() }
        HomeWidget().updateAll(context)
    }
}

/** The refresh button. */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val failed = (context.applicationContext as SmartHommyApp).container.quick.refresh()
        if (failed != null) withContext(Dispatchers.Main) { Toast.makeText(context, failed, Toast.LENGTH_SHORT).show() }
        HomeWidget().updateAll(context)
    }
}

private fun color(c: Color) = ColorProvider(c)

@Composable
private fun WidgetContent(snapshot: HomeSnapshot?) {
    Column(
        GlanceModifier.fillMaxSize().background(color(Palette.Ground)).cornerRadius(24.dp).padding(12.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "SmartHommy",
                style = TextStyle(color = color(Palette.Text), fontSize = 15.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity<MainActivity>()),
            )
            snapshot?.let {
                val at = Instant.ofEpochMilli(it.savedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
                Text(at, style = TextStyle(color = color(Palette.Muted), fontSize = 12.sp), modifier = GlanceModifier.padding(end = 6.dp))
            }
            Image(
                ImageProvider(R.drawable.ic_widget_refresh),
                contentDescription = "Refresh",
                modifier = GlanceModifier.size(28.dp).padding(4.dp).clickable(actionRunCallback<RefreshWidgetAction>()),
            )
        }
        val devices = snapshot?.let { widgetDevices(it.devices) }.orEmpty()
        when {
            snapshot == null -> Message("Open SmartHommy to load your home")
            devices.isEmpty() -> Message("No devices yet. Star devices in the app to put them here.")
            else -> devices.chunked(2).forEachIndexed { i, row ->
                if (i > 0) Spacer(GlanceModifier.height(8.dp))
                Row(GlanceModifier.fillMaxWidth()) {
                    DeviceCell(row[0], GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(8.dp))
                    if (row.size > 1) DeviceCell(row[1], GlanceModifier.defaultWeight()) else Box(GlanceModifier.defaultWeight()) {}
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text,
        style = TextStyle(color = color(Palette.Muted), fontSize = 13.sp),
        modifier = GlanceModifier.padding(4.dp).clickable(actionStartActivity<MainActivity>()),
    )
}

@Composable
private fun DeviceCell(device: Device, modifier: GlanceModifier) {
    val on = device.online && device.isOn() == true
    val tap = if (device.online && device.canToggle()) {
        actionRunCallback<ToggleDeviceAction>(actionParametersOf(DeviceKey to device.id))
    } else {
        actionStartActivity<MainActivity>()
    }
    val status = device.statusLine()
    Column(
        modifier
            .height(56.dp)
            .background(color(if (on) Palette.Text else Palette.Surface))
            .cornerRadius(16.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clickable(tap)
            .semantics { contentDescription = "${device.name}, $status" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            device.name,
            maxLines = 1,
            style = TextStyle(color = color(if (on) Palette.Ground else Palette.Text), fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
        Text(status, maxLines = 1, style = TextStyle(color = color(if (on) Palette.OnLight else Palette.Muted), fontSize = 12.sp))
    }
}
