package com.smarthommy.app.presence

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.smarthommy.app.SmartHommyApp
import com.smarthommy.app.data.PresencePlatform
import com.smarthommy.app.data.PresenceRepository
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.push.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Arrive & leave through Android geofencing. Only "home" or "away" leaves the phone, never a location. */
class GeofencePresence(private val context: Context) : PresencePlatform {
    private val prefs = context.getSharedPreferences("presence", Context.MODE_PRIVATE)

    override val phoneId: String
        get() = prefs.getString(KEY_ID, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_ID, it).apply() }

    override val deviceName: String
        get() = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    override fun hasLocation() = granted(Manifest.permission.ACCESS_FINE_LOCATION)

    // Before Android 10, location permission already covered the background.
    override fun hasBackgroundLocation() =
        if (Build.VERSION.SDK_INT >= 29) granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else hasLocation()

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // Checked by the caller (enable / refresh only watch when allowed).
    override suspend fun watch(latitude: Double, longitude: Double, radiusMeters: Float) {
        if (!hasLocation()) return
        val fence = Geofence.Builder()
            .setRequestId(FENCE_ID)
            .setCircularRegion(latitude, longitude, radiusMeters)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
            // Don't flap at the edge: wait a little before reporting.
            .setNotificationResponsiveness(60_000)
            .build()
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_EXIT)
            .addGeofence(fence)
            .build()
        // Same id: replaces the fence, e.g. after the home location changed.
        LocationServices.getGeofencingClient(context).addGeofences(request, pendingIntent()).await()
        prefs.edit().putFloat(KEY_LAT, latitude.toFloat()).putFloat(KEY_LON, longitude.toFloat()).apply()
    }

    override suspend fun stopWatching() {
        LocationServices.getGeofencingClient(context).removeGeofences(pendingIntent()).await()
    }

    /** After a reboot or an app update the system forgets geofences: put it back from the last home location. */
    suspend fun rewatch() {
        if (!enabled || !prefs.contains(KEY_LAT)) return
        runCatching { watch(prefs.getFloat(KEY_LAT, 0f).toDouble(), prefs.getFloat(KEY_LON, 0f).toDouble(), PresenceRepository.RADIUS_METERS) }
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, GeofenceReceiver::class.java),
        // Geofencing fills in the event, so the intent must be mutable.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    private companion object {
        const val FENCE_ID = "home"
        const val KEY_ID = "phoneId"
        const val KEY_ENABLED = "enabled"
        const val KEY_LAT = "lat"
        const val KEY_LON = "lon"
    }
}

/** The system says the phone crossed the circle around home. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val home = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> true
            Geofence.GEOFENCE_TRANSITION_EXIT -> false
            else -> return
        }
        val container = (context.applicationContext as SmartHommyApp).container
        if (!container.geofence.enabled) return
        val pending = goAsync()
        container.scope.launch {
            try {
                // The app may have just been started for this: wait for the saved session.
                val session = withTimeoutOrNull(5_000) { container.session.state.first { it !is SessionState.Loading } }
                if (session is SessionState.LoggedIn) container.presence.report(home)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Puts the geofence back after a reboot or an app update. */
class GeofenceRestarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val container = (context.applicationContext as SmartHommyApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                container.geofence.rewatch()
            } finally {
                pending.finish()
            }
        }
    }
}
