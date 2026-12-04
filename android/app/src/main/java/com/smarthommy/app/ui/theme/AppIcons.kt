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
