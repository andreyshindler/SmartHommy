package com.smarthommy.app.data.model

import kotlinx.serialization.Serializable

/** `GET /api/v1/google`: the Google Assistant link as the app sees it. */
@Serializable
data class GoogleStatus(
    /** False when the server has no Google client id / secret / project in its .env. */
    val configured: Boolean = false,
    /** What to enter in Google's developer console. */
    val fulfillmentUrl: String = "",
    val authorizeUrl: String = "",
    val tokenUrl: String = "",
    val linked: Boolean = false,
    val linkedAt: String? = null,
    val lastUsedAt: String? = null,
    /** Instant updates through HomeGraph (a service-account key is set). */
    val reportState: Boolean = false,
    /** A PIN is set, so Google can unlock locks after asking for it. */
    val unlockByVoice: Boolean = false,
    val hiddenDeviceIds: List<String> = emptyList(),
    val hiddenSceneIds: List<String> = emptyList(),
    /** Devices Google has no type or trait for, e.g. cameras and motion sensors. */
    val unsupportedDeviceIds: List<String> = emptyList(),
)

/** `PATCH /api/v1/google`: either list replaces the stored one. */
@Serializable
data class GoogleVisibility(val hiddenDeviceIds: List<String>? = null, val hiddenSceneIds: List<String>? = null)
