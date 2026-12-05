package com.smarthommy.app.quick

import android.content.Context

/** What one Quick Settings tile does: switch a device or run a scene. */
sealed interface TileTarget {
    val id: String
    val name: String

    data class Device(override val id: String, override val name: String) : TileTarget
    data class Scene(override val id: String, override val name: String) : TileTarget

    /** Stored as "device:<id>" or "scene:<id>", with the name kept beside it for when the home isn't loaded. */
    fun key() = when (this) {
        is Device -> "device:$id"
        is Scene -> "scene:$id"
    }

    companion object {
        fun parse(key: String?, name: String?): TileTarget? {
            val (kind, id) = key?.split(":", limit = 2)?.takeIf { it.size == 2 && it[1].isNotBlank() } ?: return null
            return when (kind) {
                "device" -> Device(id, name.orEmpty())
                "scene" -> Scene(id, name.orEmpty())
                else -> null
            }
        }
    }
}

/** The three tiles SmartHommy offers in Quick Settings, and what each is set to. */
class TileSlots(context: Context) {
    private val prefs = context.getSharedPreferences("tiles", Context.MODE_PRIVATE)

    operator fun get(slot: Int): TileTarget? = TileTarget.parse(prefs.getString("slot$slot", null), prefs.getString("slot${slot}Name", null))

    operator fun set(slot: Int, target: TileTarget?) {
        prefs.edit().apply {
            if (target == null) {
                remove("slot$slot")
                remove("slot${slot}Name")
            } else {
                putString("slot$slot", target.key())
                putString("slot${slot}Name", target.name)
            }
        }.apply()
    }

    fun all(): List<TileTarget?> = (1..COUNT).map { get(it) }

    fun clear() = (1..COUNT).forEach { set(it, null) }

    companion object {
        const val COUNT = 3
        val services = listOf(Tile1::class.java, Tile2::class.java, Tile3::class.java)
    }
}
