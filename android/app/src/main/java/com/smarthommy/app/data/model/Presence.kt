package com.smarthommy.app.data.model

import kotlinx.serialization.Serializable

/** `GET /api/v1/presence`. */
@Serializable
data class PresenceStatus(val anyoneHome: Boolean? = null, val phones: List<PhonePresence> = emptyList())

@Serializable
data class PhonePresence(val id: String, val name: String, val home: Boolean, val updatedAt: String)

@Serializable
data class PresenceReport(val name: String, val home: Boolean)
