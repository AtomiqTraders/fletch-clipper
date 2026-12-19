package studio.fletch.clipper.engine

import java.util.Locale

data class HeatmapPeak(
    val startSec: Double,
    val endSec: Double,
    val intensity: Double
)

data class VideoMetadata(
    val title: String,
    val durationSec: Double,
    val heatmapPeaks: List<HeatmapPeak>
)

data class TranscriptWord(
    val word: String,
    val startSec: Double,
    val endSec: Double
)

data class TranscriptSegment(
    val startSec: Double,
    val endSec: Double,
    val text: String
)

data class TranscriptResult(
    val fullText: String,
    val segments: List<TranscriptSegment>,
    val words: List<TranscriptWord>
)

data class HookCandidate(
    val rank: Int,
    val title: String,
    val hookLine: String,
    val startSec: Double,
    val endSec: Double,
    val viralScore: Int,
    val reason: String
)

data class AnalysisResult(
    val videoTitle: String,
    val durationSec: Double,
    val videoUrl: String,
    val heatmapPeaksCount: Int,
    val wordCount: Int,
    val modelUsed: String,
    val hooks: List<HookCandidate>,
    val transcript: TranscriptResult
)

fun formatSec(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
