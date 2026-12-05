package com.smarthommy.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Stroke icons drawn from the same 24×24 paths as the mockups. Tint them with Icon(tint = …). */
object AppIcons {
    private fun icon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { d ->
                addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val Home by lazy { icon("home", "M3 11l9-7 9 7v9a1 1 0 0 1-1 1h-5v-6h-6v6H4a1 1 0 0 1-1-1z") }
    val Grid by lazy { icon("grid", "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z") }
    val Bolt by lazy { icon("bolt", "M13 2L4 14h7l-1 8 9-12h-7z") }
    val Plug by lazy { icon("plug", "M9 2v6M15 2v6M6 8h12v4a6 6 0 0 1-12 0zM12 18v4") }
    val Settings by lazy {
        icon(
            "settings",
            "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6",
            "M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z",
        )
    }
    val Back by lazy { icon("back", "M15 18l-6-6 6-6") }
    val More by lazy { icon("more", "M5 12h.01M12 12h.01M19 12h.01") }
    val Power by lazy { icon("power", "M12 3v9M6.3 6.3a8 8 0 1 0 11.4 0") }
    val Plus by lazy { icon("plus", "M12 5v14M5 12h14") }
    val Minus by lazy { icon("minus", "M5 12h14") }
    val Sync by lazy { icon("sync", "M21 12a9 9 0 0 1-15.5 6.2L3 16M3 12a9 9 0 0 1 15.5-6.2L21 8M21 3v5h-5M3 21v-5h5") }
    val Star by lazy { icon("star", "M12 3l2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3 6.5 20.2l1-6.2L3 9.6l6.2-.9z") }
    val Eye by lazy { icon("eye", "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z", "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6") }
    val Edit by lazy { icon("edit", "M4 20h4L19 9l-4-4L4 16zM13.5 6.5l4 4") }
    val Trash by lazy { icon("trash", "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3") }
    val Play by lazy { icon("play", "M7 4l13 8-13 8z") }
    val Pause by lazy { icon("pause", "M7 4h3v16H7zM14 4h3v16h-3z") }
    val Stop by lazy { icon("stop", "M6 6h12v12H6z") }
    val VolumeOn by lazy { icon("volume", "M4 9h4l5-4v14l-5-4H4z", "M16.5 8.5a5 5 0 0 1 0 7M19 6a8.5 8.5 0 0 1 0 12") }
    val VolumeOff by lazy { icon("volume-off", "M4 9h4l5-4v14l-5-4H4z", "M17 9l5 6M22 9l-5 6") }
    val Clock by lazy { icon("clock", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18", "M12 7v5l3 2") }
    val Close by lazy { icon("close", "M6 6l12 12M18 6L6 18") }

    // Scenes
    val Sun by lazy {
        icon("sun", "M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8", "M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4")
    }
    val Moon by lazy { icon("moon", "M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z") }
    val Film by lazy { icon("film", "M3 5h18v14H3zM7 5v14M17 5v14M3 9h4M3 15h4M17 9h4M17 15h4") }
    val Door by lazy { icon("door", "M5 21V3h11v18M16 21h3M12 12h.01M3 21h2") }
    val Mic by lazy { icon("mic", "M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3z", "M5 11a7 7 0 0 0 14 0M12 18v3") }
    val Bell by lazy { icon("bell", "M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9", "M10.3 21a1.94 1.94 0 0 0 3.4 0") }
    val Copy by lazy { icon("copy", "M9 9h11v11H9z", "M5 15H4V4h11v1") }
    val Check by lazy { icon("check", "M5 12l5 5 9-10") }
    val Sparkle by lazy { icon("sparkle", "M12 3l2 6 6 2-6 2-2 6-2-6-6-2 6-2z") }

    /** Icons a scene can have, by the name stored on the server. */
    val sceneIcons: List<Pair<String, ImageVector>> by lazy {
        listOf("sparkle" to Sparkle, "sun" to Sun, "moon" to Moon, "film" to Film, "door" to Door, "bulb" to Bulb, "home" to Home)
    }

    fun forScene(name: String?): ImageVector = sceneIcons.firstOrNull { it.first == name }?.second ?: Sparkle

    // Rooms
    val Sofa by lazy { icon("sofa", "M5 11V8a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v3", "M3 11h3v3h12v-3h3v6H3zM6 17v2M18 17v2") }
    val Bed by lazy { icon("bed", "M3 6v13M21 19v-6a3 3 0 0 0-3-3h-7v4M3 14h18", "M6.5 10.5h1") }
    val Pot by lazy { icon("pot", "M4 10h16v5a5 5 0 0 1-5 5H9a5 5 0 0 1-5-5zM2 10h2M20 10h2M9 6c0-1 1-1 1-2M14 6c0-1 1-1 1-2") }
    val Bath by lazy { icon("bath", "M3 12h18v2a6 6 0 0 1-6 6H9a6 6 0 0 1-6-6zM6 12V6a2 2 0 0 1 4 0M7 20l-1 2M17 20l1 2") }
    val Desk by lazy { icon("desk", "M3 4h18v12H3zM8 20h8M12 16v4") }
    val Leaf by lazy { icon("leaf", "M5 19C5 10 10 5 20 5c0 10-5 15-14 15zM5 19l8-8") }

    /** Icons a room can have, by the name stored on the server. */
    val roomIcons: List<Pair<String, ImageVector>> by lazy {
        listOf("sofa" to Sofa, "bed" to Bed, "kitchen" to Pot, "bath" to Bath, "desk" to Desk, "garden" to Leaf, "door" to Door)
    }

    fun forRoom(name: String?): ImageVector = roomIcons.firstOrNull { it.first == name }?.second ?: Home

    // Device kinds
    val Bulb by lazy { icon("bulb", "M9 18h6M10 21h4M12 3a6 6 0 0 0-4 10.5c.7.7 1 1.5 1 2.5h6c0-1 .3-1.8 1-2.5A6 6 0 0 0 12 3z") }
    val Thermo by lazy { icon("thermo", "M14 14.76V4a2 2 0 0 0-4 0v10.76a4 4 0 1 0 4 0z") }
    val Wind by lazy { icon("wind", "M3 8h11a3 3 0 1 0-3-3M3 16h15a3 3 0 1 1-3 3M3 12h18") }
    val Lock by lazy { icon("lock", "M5 11h14v10H5zM8 11V7a4 4 0 0 1 8 0v4") }
    val Blinds by lazy { icon("blinds", "M4 4h16M5 4v12M19 4v12M5 8h14M5 12h14M12 16v4") }
    val Speaker by lazy { icon("speaker", "M6 3h12v18H6zM9 14a3 3 0 1 0 6 0a3 3 0 1 0 -6 0M12 7h.01") }
    val Camera by lazy { icon("camera", "M3 7h12v10H3zM15 10l6-3v10l-6-3") }
    val Gauge by lazy { icon("gauge", "M12 14l3-3M3.3 17a9 9 0 1 1 17.4 0") }

    fun forKind(kind: String): ImageVector = when (kind) {
        "light" -> Bulb
        "plug" -> Plug
        "switch" -> Power
        "thermostat" -> Thermo
        "blinds" -> Blinds
        "purifier", "fan" -> Wind
        "lock" -> Lock
        "camera" -> Camera
        "speaker" -> Speaker
        "sensor" -> Gauge
        else -> Grid
    }
}
