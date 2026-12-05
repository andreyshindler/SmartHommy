package com.smarthommy.app.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.smarthommy.app.MainActivity
import com.smarthommy.app.R
import com.smarthommy.app.SmartHommyApp
import com.smarthommy.app.data.PushPlatform
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.FirebaseSettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Firebase, started at run time with the settings the server hands out, so
 * the app needs no google-services.json. The settings are kept so Firebase
 * can start again when a message wakes the app.
 */
class FirebasePush(private val context: Context) : PushPlatform {
    private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)

    override fun notificationsAllowed(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    override val deviceName: String
        get() = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    override suspend fun token(settings: FirebaseSettings): String {
        start(settings)
        prefs.edit().putString(KEY, AppJson.encodeToString(FirebaseSettings.serializer(), settings)).apply()
        return FirebaseMessaging.getInstance().token.await()
    }

    override suspend fun deleteToken() {
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseMessaging.getInstance().deleteToken().await()
    }

    /** At app start: Firebase with the last settings, if any. */
    fun startFromLastSettings() {
        val saved = prefs.getString(KEY, null) ?: return
        runCatching { start(AppJson.decodeFromString(FirebaseSettings.serializer(), saved)) }
    }

    private fun start(s: FirebaseSettings) {
        val options = FirebaseOptions.Builder()
            .setProjectId(s.projectId)
            .setApplicationId(s.applicationId)
            .setApiKey(s.apiKey)
            .setGcmSenderId(s.senderId)
            .build()
        val current = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (current?.options == options) return
        // Another server with another Firebase project: start over with this one.
        current?.delete()
        FirebaseApp.initializeApp(context, options)
    }

    private companion object {
        const val KEY = "firebase"
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { t ->
        if (t.isSuccessful) cont.resume(t.result) else cont.resumeWithException(t.exception ?: IllegalStateException("Firebase task failed"))
    }
}

object Notifications {
    const val CHANNEL = "automations"

    fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL, "Automations", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Messages your automations send"
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun show(context: Context, title: String, body: String, tag: String?) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFF7B538.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            // The same tag replaces the last one ("door still open" doesn't pile up).
            manager.notify(tag, if (tag == null) System.currentTimeMillis().toInt() else 1, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and now.
        }
    }
}

/** Receives SmartHommy's data messages and new tokens. */
class SmartHommyMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val body = message.data["body"] ?: return
        Notifications.show(this, message.data["title"] ?: "SmartHommy", body, message.data["tag"])
    }

    override fun onNewToken(token: String) {
        val container = (application as SmartHommyApp).container
        container.scope.launch { container.push.onNewToken(token) }
    }
}
