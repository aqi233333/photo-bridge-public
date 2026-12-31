package com.photobridge.app.prototype.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

private fun strokeIcon(name: String, vararg paths: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        paths.forEach { d ->
            addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

object PBIcons {
    val back = strokeIcon("back", "M15 18l-6-6 6-6")
    val plus = strokeIcon("plus", "M12 5v14M5 12h14")
    val image = strokeIcon(
        "image",
        "M3 6.5h18v15H3z",
        "M6 13.5l4-4 5 5 2-2 4 4",
        "M8.5 9.5a1.4 1.4 0 100.01 0z",
    )
    val camera = strokeIcon(
        "camera",
        "M4 8h3.2l1.8-2.2h6L16.8 8H20v11H4z",
        "M12 13.2a3.4 3.4 0 100.01 0z",
    )
    val folder = strokeIcon("folder", "M3 7h6l2 2h10v10H3z")
    val undo = strokeIcon(
        "undo",
        "M9.5 14.5L4.5 9.5l5-5",
        "M4.5 9.5h8.6a6.4 6.4 0 010 12.8H8.5",
    )
    val redo = strokeIcon(
        "redo",
        "M14.5 14.5l5-5-5-5",
        "M19.5 9.5H10.9a6.4 6.4 0 000 12.8h4.6",
    )
    val eye = strokeIcon(
        "eye",
        "M2.5 12S6 6.3 12 6.3 21.5 12 21.5 12 18 17.7 12 17.7 2.5 12 2.5 12z",
        "M12 9.4a2.6 2.6 0 100.01 0z",
    )
    val download = strokeIcon(
        "download",
        "M12 3.5v11.5",
        "M7.5 10.5l4.5 4.5 4.5-4.5",
        "M4.5 20h15",
    )
    val close = strokeIcon("close", "M6 6l12 12M18 6L6 18")
    val alert = strokeIcon("alert", "M12 3.8L21 19H3z", "M12 9v4.2", "M12 16.2v.4")
    val link = strokeIcon(
        "link",
        "M10 14a4 4 0 005.7 0l2.8-2.8a4 4 0 00-5.7-5.7L11.5 6.8",
        "M14 10a4 4 0 00-5.7 0l-2.8 2.8a4 4 0 005.7 5.7l1.3-1.3",
    )
    val unlink = strokeIcon(
        "unlink",
        "M10 14a4 4 0 005.7 0l2.8-2.8a4 4 0 00-5.7-5.7",
        "M14 10a4 4 0 00-5.7 0L5.5 12.8a4 4 0 005.7 5.7",
        "M4 4l16 16",
    )
    val reset = strokeIcon(
        "reset",
        "M4 12a8 8 0 1014.2-5.1",
        "M4 4.5V10h5.5",
    )
    val pencil = strokeIcon(
        "pencil",
        "M4.5 19.5l4.2-1 10-10a2.1 2.1 0 00-3-3l-10 10z",
        "M13.5 7.5l3 3",
    )
    val archive = strokeIcon("archive", "M3 4h18v5H3z", "M5 9v11h14V9", "M10 13h4")
    val trash = strokeIcon(
        "trash",
        "M4.5 7h15",
        "M9.5 7V4.8h5V7",
        "M6.8 7l1 12.2h8.4L17.2 7",
        "M10.5 10.5v5M13.5 10.5v5",
    )
    val chevronDown = strokeIcon("chevronDown", "M6 9l6 6 6-6")
    val chevronUp = strokeIcon("chevronUp", "M6 15l6-6 6 6")
    val chevronLeft = strokeIcon("chevronLeft", "M15 6l-6 6 6 6")
    val chevronRight = strokeIcon("chevronRight", "M9 6l6 6-6 6")
    val more = strokeIcon("more", "M5 12h.01", "M12 12h.01", "M19 12h.01")
    val minus = strokeIcon("minus", "M6 12h12")
    val focus = strokeIcon(
        "focus",
        "M12 3v4M12 17v4M3 12h4M17 12h4",
        "M12 7a5 5 0 100.01 0z",
    )
    val histogram = strokeIcon(
        "histogram",
        "M4 19v-7M8.5 19V7M13 19v-4M17.5 19V4M21 19v-9",
    )
    val lock = strokeIcon(
        "lock",
        "M7 11V8a5 5 0 0110 0v3",
        "M5 11h14v9H5z",
    )
    val unlock = strokeIcon(
        "unlock",
        "M7 11V8a5 5 0 019.5-2.2",
        "M5 11h14v9H5z",
    )
}
