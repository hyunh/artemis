package hyunh.artemis.host.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The line icons of the Host, drawn on a 24 × 24 grid. They are drawn here rather than taken from an icon library, which
 * would add a dependency and a license notice for a dozen shapes.
 */
object HostIcons {
    val Network = icon("M7 20V5 M3.5 8.5L7 5l3.5 3.5 M17 4v15 M13.5 15.5L17 19l3.5-3.5")
    val Layout = icon("M12 3.5l8.5 4.5-8.5 4.5L3.5 8z M3.5 12l8.5 4.5 8.5-4.5 M3.5 16l8.5 4.5 8.5-4.5")
    val Database = icon("M4.5 6a7.5 2.8 0 1 0 15 0a7.5 2.8 0 1 0-15 0 M4.5 6v12c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8V6 M4.5 12c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8")
    val Preferences = icon("M4 7h8 M17 7h3 M12 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0 M4 17h3 M12 17h8 M7 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0")
    val Search = icon("M4.5 11a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0-13 0 M15.8 15.8L20 20")
    val Clear = icon("M4.5 7h15 M9.5 7V4.5h5V7 M6.5 7l.8 12.5h9.4L17.5 7 M10.3 11v5 M13.7 11v5")
    val Capture = icon("M4 9V5.5A1.5 1.5 0 0 1 5.5 4H9 M15 4h3.5A1.5 1.5 0 0 1 20 5.5V9 M20 15v3.5a1.5 1.5 0 0 1-1.5 1.5H15 M9 20H5.5A1.5 1.5 0 0 1 4 18.5V15 M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0")
    val Refresh = icon("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L19.5 9 M19.5 4.5V9H15")
    val Close = icon("M6 6l12 12 M18 6L6 18")
    val Table = icon("M4 5.5h16v13H4z M4 10h16 M10 10v8.5")
    val File = icon("M6 3.5h8L18.5 8v12.5H6z M13.5 3.5V8.5h5")
    val Language = icon("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0 M3.5 12h17 M12 3.5c-5 5-5 12 0 17 M12 3.5c5 5 5 12 0 17")
    val Theme = icon("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0 M12 3.5v17 M12 8l5-2.8 M12 12.5l8-4 M12 17l8-4")
    val Pointer = icon("M5 4l14.5 6-6.3 2.4L10.6 19z")
    val ChevronDown = icon("M6.5 9.5L12 15l5.5-5.5")
    val ChevronRight = icon("M9.5 6.5L15 12l-5.5 5.5")
    val ChevronLeft = icon("M14.5 6.5L9 12l5.5 5.5")
    val Check = icon("M5 12.5l4.5 4.5L19 7.5")
    val Copy = icon("M9 9h11v11H9z M15 9V4H4v11h5")
    val Info = icon("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0 M12 11v5.5 M12 7.6v.1")

    private fun icon(path: String): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
