package com.pureplay.player.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Original monochrome vector icons for PurePlay (24×24 viewport). Tinted at use site. */
object PureIcons {

    private fun icon(name: String, strokes: List<String> = emptyList(), fills: List<String> = emptyList(), strokeWidth: Float = 1.8f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            fills.forEach { addPath(addPathNodes(it), fill = SolidColor(Color.White)) }
            strokes.forEach {
                addPath(
                    addPathNodes(it), stroke = SolidColor(Color.White), strokeLineWidth = strokeWidth,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0z"

    val FolderStack = icon("FolderStack", listOf(
        "M7 6V5.5A1.5 1.5 0 0 1 8.5 4h3l1.5 1.5h5.5A1.5 1.5 0 0 1 20 7v7.5A1.5 1.5 0 0 1 18.5 16H18",
        "M3 9.5A1.5 1.5 0 0 1 4.5 8h3.5l1.5 1.5h6.5A1.5 1.5 0 0 1 17.5 11v7.5A1.5 1.5 0 0 1 16 20H4.5A1.5 1.5 0 0 1 3 18.5z",
    ))

    val Folder = icon("Folder", listOf(
        "M3 7A1.5 1.5 0 0 1 4.5 5.5H9l2 2h8.5A1.5 1.5 0 0 1 21 9v9a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18z",
    ))

    val Cast = icon("Cast", listOf(
        "M3 8.5V6.5A1.5 1.5 0 0 1 4.5 5h15A1.5 1.5 0 0 1 21 6.5v11a1.5 1.5 0 0 1-1.5 1.5H14",
        "M3 12a7 7 0 0 1 7 7",
        "M3 15.5a3.5 3.5 0 0 1 3.5 3.5",
    ), fills = listOf(circle(3.6f, 18.4f, 1.1f)))

    val ShuffleAll = icon("ShuffleAll", listOf(
        "M3 17h2.8c2.2 0 3.6-1.1 4.7-2.9l2.9-4.6C14.5 7.7 15.9 7 18 7h3",
        "M18 4l3 3-3 3",
        "M3 7h2.8c1.5 0 2.6.5 3.5 1.4",
        "M14.6 15.6c.9.9 2 1.4 3.4 1.4h3",
        "M18 14l3 3-3 3",
    ))

    val ShuffleFolders = icon("ShuffleFolders", listOf(
        "M2.5 6.5A1.5 1.5 0 0 1 4 5h4.5l2 2H20a1.5 1.5 0 0 1 1.5 1.5v10A1.5 1.5 0 0 1 20 20H4a1.5 1.5 0 0 1-1.5-1.5z",
        "M6.5 16.5h1.2c1.1 0 1.8-.5 2.4-1.4l1.6-2.6c.6-.9 1.3-1.4 2.4-1.4h3.4",
        "M15.8 9.4l1.7 1.7-1.7 1.7",
        "M6.5 11.1h1.2c.8 0 1.4.3 1.9.8",
        "M13.2 15.8c.5.5 1.1.7 1.9.7h2.4",
        "M15.8 14.8l1.7 1.7-1.7 1.7",
    ), strokeWidth = 1.6f)

    val ShuffleWithinFolders = icon("ShuffleWithinFolders", listOf(
        "M8 15.5V3.5l4.5 1.4",
        circle(5.5f, 15.5f, 2.5f),
        "M11.5 20h1.3c1.2 0 2-.6 2.6-1.6l1.5-2.7c.6-1 1.4-1.5 2.6-1.5h1.9",
        "M19.8 12.5l1.6 1.7-1.6 1.7",
        "M11.5 14.2h1.3c.8 0 1.4.3 1.9.8",
        "M17.6 19.2c.5.5 1.1.8 1.9.8h1.9",
        "M19.8 18.3l1.6 1.7-1.6 1.7",
    ), strokeWidth = 1.6f)

    val Previous = icon("Previous", listOf(
        "M6 5v14",
        "M18.5 5.8v12.4a.7.7 0 0 1-1.1.6L9 12.6a.7.7 0 0 1 0-1.2l8.4-6.2a.7.7 0 0 1 1.1.6z",
    ))

    val Next = icon("Next", listOf(
        "M18 5v14",
        "M5.5 5.8v12.4a.7.7 0 0 0 1.1.6L15 12.6a.7.7 0 0 0 0-1.2L6.6 5.2a.7.7 0 0 0-1.1.6z",
    ))

    val Play = icon("Play", fills = listOf("M8 5.3v13.4a1 1 0 0 0 1.5.86l10.6-6.7a1 1 0 0 0 0-1.72L9.5 4.44A1 1 0 0 0 8 5.3z"))

    val Pause = icon("Pause", fills = listOf(
        "M7 4.5h2.5a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-13a1 1 0 0 1 1-1z",
        "M14.5 4.5H17a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-2.5a1 1 0 0 1-1-1v-13a1 1 0 0 1 1-1z",
    ))

    val Repeat = icon("Repeat", listOf(
        "M17 3l3 3-3 3",
        "M4 11v-1a4 4 0 0 1 4-4h12",
        "M7 21l-3-3 3-3",
        "M20 13v1a4 4 0 0 1-4 4H4",
    ))

    val RepeatOne = icon("RepeatOne", listOf(
        "M17 3l3 3-3 3",
        "M4 11v-1a4 4 0 0 1 4-4h12",
        "M7 21l-3-3 3-3",
        "M20 13v1a4 4 0 0 1-4 4H4",
        "M11 10.5l1.3-1v5",
    ))

    val MusicNote = icon("MusicNote", listOf(
        "M9 17.5V5.5l11-2v12",
        circle(6.5f, 17.5f, 2.5f),
        circle(17.5f, 15.5f, 2.5f),
    ))

    val Waveform = icon("Waveform", listOf("M4 10v4", "M8 6.5v11", "M12 9v6", "M16 4.5v15", "M20 10v4"))

    val Search = icon("Search", listOf(circle(11f, 11f, 6.5f), "M20 20l-4.3-4.3"))
    val Back = icon("Back", listOf("M15 18l-6-6 6-6"))
    val Close = icon("Close", listOf("M6 6l12 12", "M18 6L6 18"))
    val Check = icon("Check", listOf("M5 12.5l4.5 4.5L19 7.5"))
    val CheckboxEmpty = icon("CheckboxEmpty", listOf("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z"), strokeWidth = 1.5f)
    val CheckboxChecked = icon("CheckboxChecked",
        strokes = listOf("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M8 12.2l2.8 2.8L16.5 9.2"), strokeWidth = 1.5f)
    val CheckboxPartial = icon("CheckboxPartial",
        strokes = listOf("M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M8.5 12h7"), strokeWidth = 1.5f)
    val ChevronRight = icon("ChevronRight", listOf("M9.5 6.5l5.5 5.5-5.5 5.5"))
    /** List with a small note: opens the Active Playlist. */
    val ListMusic = icon("ListMusic", listOf("M3.5 6h12", "M3.5 11h12", "M3.5 16h7", "M17.5 17.5V8.5l3.5-1", circle(15.5f, 17.5f, 2f)))
    val ChevronDown = icon("ChevronDown", listOf("M6.5 9.5l5.5 5.5 5.5-5.5"))
    val Add = icon("Add", listOf("M12 5v14", "M5 12h14"))
    val Phone = icon("Phone", listOf("M8 2.5h8A1.5 1.5 0 0 1 17.5 4v16a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 20V4A1.5 1.5 0 0 1 8 2.5z", "M11 18.5h2"))
    val Receiver = icon("Receiver", listOf("M3 7.5h18v9H3z", "M6 19v-2.5", "M18 19v-2.5", "M6.5 12h4"), fills = listOf(circle(16f, 12f, 1.6f)))
    val Refresh = icon("Refresh", listOf("M20 12a8 8 0 1 1-2.6-5.9L20 8.5", "M20 3.5v5h-5"))
    val Remove = icon("Remove", listOf("M7 12h10"))

    private const val FOLDER_OUTLINE = "M2.5 6A1.5 1.5 0 0 1 4 4.5h5l2 2h9A1.5 1.5 0 0 1 21.5 8v10A1.5 1.5 0 0 1 20 19.5H4A1.5 1.5 0 0 1 2.5 18z"
    val PreviousFolder = icon("PreviousFolder", listOf(FOLDER_OUTLINE, "M16.5 13H7.5", "M10.5 10l-3 3 3 3"), strokeWidth = 1.5f)
    val NextFolder = icon("NextFolder", listOf(FOLDER_OUTLINE, "M7.5 13h9", "M13.5 10l3 3-3 3"), strokeWidth = 1.5f)
    val Speaker = icon("Speaker",
        strokes = listOf("M15.5 8.5a5 5 0 0 1 0 7", "M18.5 5.5a9 9 0 0 1 0 13"),
        fills = listOf("M3 9.5h3.5L11 5.5v13l-4.5-4H3z"))
}
