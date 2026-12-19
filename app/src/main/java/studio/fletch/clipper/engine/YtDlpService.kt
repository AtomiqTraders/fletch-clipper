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

    @Volatile
    private var updatedThisSession = false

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
        val status = YoutubeDL.getInstance().updateYoutubeDL(
            context.applicationContext,
            YoutubeDL.UpdateChannel._NIGHTLY
        )
        updatedThisSession = true
        "yt-dlp nightly: ${status?.name ?: "DONE"}"
    }

    suspend fun fetchMetadata(
        context: Context,
        url: String,
        onStatus: (String) -> Unit = {}
    ): VideoMetadata = withContext(Dispatchers.IO) {
        ensureInit(context)
        try {
            runFetchMetadata(url, null)
        } catch (firstErr: Throwable) {
            if (!updatedThisSession) {
                onStatus("1/4 Updating yt-dlp (nightly) and retrying metadata...")
                runCatching { updateBinary(context) }
                try {
                    return@withContext runFetchMetadata(url, null)
                } catch (_: Throwable) {
                    // Fall through to android_vr client
                }
            }
            onStatus("1/4 Retrying metadata via Android VR client...")
            runFetchMetadata(url, "youtube:player_client=android_vr")
        }
    }

    private fun runFetchMetadata(url: String, extractorArgs: String?): VideoMetadata {
        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--force-ipv4")
            addOption("--no-cache-dir")
            addOption("--socket-timeout", "20")
            addOption("--retries", "3")
            if (extractorArgs != null) {
                addOption("--extractor-args", extractorArgs)
            }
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

        return VideoMetadata(title = title, durationSec = duration, heatmapPeaks = peaks)
    }

    suspend fun downloadAudio(
        context: Context,
        url: String,
        onStatus: (String) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        ensureInit(context)
        val workDir = File(context.cacheDir, "fletch_audio_work")

        val fmtAudio = "worstaudio[ext=m4a]/worstaudio[ext=webm]/worstaudio/bestaudio[filesize<24M]/18"
        val attempts: List<Pair<String, YoutubeDLRequest.() -> Unit>> = listOf(
            "android_vr" to {
                addOption("--extractor-args", "youtube:player_client=android_vr")
                addOption("-f", fmtAudio)
            },
            "android_sdkless" to {
                addOption("--extractor-args", "youtube:player_client=android_sdkless")
                addOption("-f", fmtAudio)
            },
            "ios" to {
                addOption("--extractor-args", "youtube:player_client=ios")
                addOption("-f", fmtAudio)
            },
            "tv_embedded" to {
                addOption("--extractor-args", "youtube:player_client=tv_embedded")
                addOption("-f", fmtAudio)
            },
            "default" to {
                addOption("-f", fmtAudio)
            }
        )

        val errors = mutableListOf<String>()
        var didAutoUpdate = updatedThisSession

        for ((idx, pair) in attempts.withIndex()) {
            val (label, configure) = pair
            if (idx > 0) {
                onStatus("2/4 Trying YouTube $label client...")
            }
            try {
                return@withContext executeAudioAttempt(url, workDir, configure)
            } catch (t: Throwable) {
                if (!didAutoUpdate) {
                    didAutoUpdate = true
                    onStatus("2/4 Updating yt-dlp to nightly build...")
                    runCatching { updateBinary(context) }
                    try {
                        onStatus("2/4 Retrying $label after nightly update...")
                        return@withContext executeAudioAttempt(url, workDir, configure)
                    } catch (retryErr: Throwable) {
                        errors.add("$label: ${shortError(retryErr)}")
                    }
                } else {
                    errors.add("$label: ${shortError(t)}")
                }
            }
        }

        throw IllegalStateException("Audio download failed:\n" + errors.takeLast(3).joinToString("\n"))
    }

    private fun shortError(t: Throwable): String {
        val raw = t.message.orEmpty().trim()
        val errLine = raw.lines().lastOrNull { it.contains("ERROR:", ignoreCase = true) }
            ?: raw.lines().lastOrNull { it.isNotBlank() }
            ?: t.javaClass.simpleName
        return errLine.replace("ERROR:", "").trim().take(120)
    }

    private fun executeAudioAttempt(
        url: String,
        workDir: File,
        configure: YoutubeDLRequest.() -> Unit
    ): File {
        if (workDir.exists()) workDir.deleteRecursively()
        workDir.mkdirs()

        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--force-ipv4")
            addOption("--no-cache-dir")
            addOption("--socket-timeout", "20")
            addOption("--retries", "3")
            addOption("--fragment-retries", "3")
            configure()
            addOption("-o", "${workDir.absolutePath}/audio.%(ext)s")
        }
        YoutubeDL.getInstance().execute(req)

        val file = workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Audio download produced no file.")

        if (file.length() > 24_800_000L) {
            val mb = file.length() / (1024 * 1024)
            throw IllegalStateException("Audio is ${mb}MB (Groq Whisper free cap is 25MB). Try a video under ~60 mins.")
        }
        return file
    }
}
