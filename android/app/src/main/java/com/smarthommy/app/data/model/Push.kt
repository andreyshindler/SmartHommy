package com.smarthommy.app.data.model

import kotlinx.serialization.Serializable

/** `GET /api/v1/push`. */
@Serializable
data class PushStatus(
    val configured: Boolean = false,
    val firebase: FirebaseSettings? = null,
    val devices: List<PushDevice> = emptyList(),
)

/** The public Firebase values the app starts Firebase with (from the server's google-services.json). */
@Serializable
data class FirebaseSettings(val projectId: String, val applicationId: String, val apiKey: String, val senderId: String)

@Serializable
data class PushDevice(val id: String, val name: String, val createdAt: String, val lastSeenAt: String)

@Serializable data class PushRegistration(val token: String, val name: String)
@Serializable data class PushToken(val token: String)
@Serializable data class PushTestResult(val sent: Int)
