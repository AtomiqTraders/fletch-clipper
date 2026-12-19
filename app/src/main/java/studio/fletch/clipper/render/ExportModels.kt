package studio.fletch.clipper.render

import android.net.Uri
import java.io.File

enum class FramingMode(val label: String) {
    CENTER_9_16("9:16 Center"),
    SPLIT_SCREEN("Split Screen")
}

enum class CaptionStyle(val label: String) {
    VIRAL_POP("Viral Pop"),
    ONE_WORD("1-Word Punch"),
    CLEAN_PILL("Clean Pill"),
    OFF("Off")
}

enum class WatermarkMode(val label: String) {
    OFF("Off"),
    SPONSOR_PNG("Sponsor PNG"),
    HANDLE("@Handle")
}

enum class WatermarkCorner(val label: String) {
    TOP_LEFT("Top Left"),
    TOP_RIGHT("Top Right")
}

data class ExportConfig(
    val framingMode: FramingMode = FramingMode.CENTER_9_16,
    val captionStyle: CaptionStyle = CaptionStyle.VIRAL_POP,
    val watermarkMode: WatermarkMode = WatermarkMode.OFF,
    val watermarkCorner: WatermarkCorner = WatermarkCorner.TOP_RIGHT,
    val watermarkHandle: String = "",
    val sponsorLogoPath: String? = null,
    val highRes1080p: Boolean = false,
    val gameplayFilePath: String? = null
)

data class GameplayAsset(
    val file: File,
    val title: String,
    val durationSec: Double,
    val sizeMb: Double
)

data class ExportedClip(
    val id: Long,
    val displayName: String,
    val uri: Uri,
    val sizeMb: Double,
    val dateAddedSec: Long
)
