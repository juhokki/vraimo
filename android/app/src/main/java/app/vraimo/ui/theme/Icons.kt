package app.vraimo.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The web app's inline SVG icons (24×24 viewBox). */
object VIcons {
    private fun stroked(name: String, d: String, width: Float = 2f) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(d),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()

    private fun filled(name: String, d: String) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(pathData = addPathNodes(d), fill = SolidColor(Color.Black)).build()

    // Navigation tabs (web/src/App.tsx)
    val Channels = stroked("channels", "M4 7h16v11H4zM9 3l3 4 3-4")
    val Schedules = stroked("schedules", "M12 7v5l3 2M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z")
    val Recordings = stroked("recordings", "M4 5h16v14H4zM8 5v14M16 5v14")
    val Settings = stroked("settings", "M4 7h9M17 7h3M4 17h3M11 17h9M15 5v4M9 15v4")

    val Play = filled("play", "M8 5.5v13l11-6.5z")
    val Refresh = stroked("refresh", "M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7")
    val Back = stroked("back", "M15 5l-7 7 7 7")
    val Search = stroked("search", "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4")
    val Fullscreen = stroked("fullscreen", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5")
    val Minus = stroked("minus", "M5 12h14")
    val Plus = stroked("plus", "M12 5v14M5 12h14")

    /** Fallback when a channel has no logo (.channel-logo background in styles.css). */
    val TvFallback = stroked(
        "tv", "M5 7h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2zM8 3l4 4 4-4", 1.5f,
    )
}
