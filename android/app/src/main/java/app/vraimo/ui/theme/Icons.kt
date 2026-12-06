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
    // Player controls
    val Pause = filled("pause", "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z")
    val Volume = stroked("volume", "M4 9h4l5-4v14l-5-4H4zM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11")
    val Muted = stroked("muted", "M4 9h4l5-4v14l-5-4H4zM16 9.5l5 5M21 9.5l-5 5")
    val Rewind = stroked("rewind", "M4 5v5h5M4.6 10a8 8 0 1 1 1.3 6")
    val FastForward = stroked("fast-forward", "M20 5v5h-5M19.4 10a8 8 0 1 0-1.3 6")
    val Info = stroked("info", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 11v6M12 7.5v.5")
    val Back = stroked("back", "M15 5l-7 7 7 7")
    val Forward = stroked("forward", "M5 12h14M13 6l6 6-6 6")
    val Search = stroked("search", "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4")
    val Fullscreen = stroked("fullscreen", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5")
    val Minus = stroked("minus", "M5 12h14")
    val Plus = stroked("plus", "M12 5v14M5 12h14")
    val Chevron = stroked("chevron", "M9 6l6 6-6 6")
    val Close = stroked("close", "M6 6l12 12M18 6L6 18")
    /** Ring of the Record button; the red dot is drawn on top (RecordIcon). */
    val RecordRing = stroked("record", "M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16z")
    /** Audio & subtitles settings (sliders). */
    val Tune = stroked("tune", "M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12M20 18h0M16 4v4M10 10v4M18 16v4")
    val Viewers = stroked("viewers", "M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM2 21v-1a6 6 0 0 1 6-6h2a6 6 0 0 1 6 6v1M16 3.5a4 4 0 0 1 0 7M18 14a6 6 0 0 1 4 5.6V21")
    val Star = stroked("star", "M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.3-4.1 5.9-.9z")
    val StarFilled = filled("star-filled", "M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.3-4.1 5.9-.9z")

    /** Fallback when a channel has no logo (.channel-logo background in styles.css). */
    val TvFallback = stroked(
        "tv", "M5 7h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2zM8 3l4 4 4-4", 1.5f,
    )
}
