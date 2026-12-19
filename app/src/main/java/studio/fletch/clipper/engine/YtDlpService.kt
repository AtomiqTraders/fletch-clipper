package studio.fletch.clipper.engine

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

object YtDlpService {
    @Volatile
    private var initialized = false

    fun ensureInit(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                YoutubeDL.getInstance().init(context.applicationContext)
                initialized = true
            }
        }
    }

    suspend fun updateBinary(context: Context): String = withContext(Dispatchers.IO) {
        ensureInit(context)
        val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext)
        "yt-dlp update: ${status?.name ?: "DONE"}"
    }

    suspend fun fetchMetadata(context: Context, url: String): VideoMetadata = withContext(Dispatchers.IO) {
        ensureInit(context)
        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
        }
        val res = YoutubeDL.getInstance().execute(req)
        val raw = res.out.orEmpty()
        val startIdx = raw.indexOf('{')
        val endIdx = raw.lastIndexOf('}')
        if (startIdx < 0 || endIdx <= startIdx) {
            throw IllegalStateException("Could not read video info. Try Update yt-dlp in Vault.")
        }
        val json = JSONObject(raw.substring(startIdx, endIdx + 1))
        val title = json.optString("title", "Untitled Video")
        val duration = json.optDouble("duration", 0.0)

        val peaks = mutableListOf<HeatmapPeak>()
        val heatmapArr = json.optJSONArray("heatmap")
        if (heatmapArr != null) {
            val rawPeaks = mutableListOf<HeatmapPeak>()
            for (i in 0 until heatmapArr.length()) {
                val item = heatmapArr.optJSONObject(i) ?: continue
                val score = item.optDouble("value", 0.0)
                if (score >= 0.45) {
                    rawPeaks.add(
                        HeatmapPeak(
                            startSec = item.optDouble("start_time", 0.0),
                            endSec = item.optDouble("end_time", 0.0),
                            intensity = score
                        )
                    )
                }
            }
            for (p in rawPeaks.sortedByDescending { it.intensity }) {
                if (peaks.none { abs(it.startSec - p.startSec) < 18.0 }) {
                    peaks.add(p)
                }
                if (peaks.size >= 8) break
            }
        }

        VideoMetadata(title = title, durationSec = duration, heatmapPeaks = peaks)
    }

    suspend fun downloadAudio(context: Context, url: String): File = withContext(Dispatchers.IO) {
        ensureInit(context)
        val workDir = File(context.cacheDir, "fletch_audio_work")
        if (workDir.exists()) workDir.deleteRecursively()
        workDir.mkdirs()

        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("-f", "worstaudio[ext=m4a]/bestaudio[ext=m4a][filesize<24M]/worstaudio")
            addOption("-o", "${workDir.absolutePath}/audio.%(ext)s")
        }
        YoutubeDL.getInstance().execute(req)

        val file = workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Audio download failed. Check link or update yt-dlp.")

        if (file.length() > 24_800_000L) {
            val mb = file.length() / (1024 * 1024)
            throw IllegalStateException("Audio is ${mb}MB (Groq Whisper free cap is 25MB). Try a video under ~60 mins.")
        }
        file
    }
}
