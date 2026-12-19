package studio.fletch.clipper.engine

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import studio.fletch.clipper.render.MediaLibrary
import java.io.File
import java.security.MessageDigest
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
        } catch (_: Throwable) {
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
        val file = runClientCascade(
            context = context,
            url = url,
            workDir = workDir,
            outputName = "audio",
            formatSpec = fmtAudio,
            stagePrefix = "2/4",
            onStatus = onStatus
        )
        if (file.length() > 24_800_000L) {
            val mb = file.length() / (1024 * 1024)
            throw IllegalStateException("Audio is ${mb}MB (Groq Whisper free cap is 25MB). Try a video under ~60 mins.")
        }
        file
    }

    suspend fun downloadSourceVideo(
        context: Context,
        url: String,
        highRes1080p: Boolean,
        onStatus: (String) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        ensureInit(context)
        val maxH = if (highRes1080p) 1080 else 720
        val cacheKey = sha1Short("${url.trim()}_$maxH")
        val cacheDir = File(context.cacheDir, "fletch_video_cache").apply { mkdirs() }
        val cached = File(cacheDir, "src_$cacheKey.mp4")
        if (cached.exists() && cached.length() > 50_000L) {
            onStatus("Using cached ${maxH}p source video...")
            return@withContext cached
        }

        // Keep cache clean (retain last 2 source videos)
        cacheDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)
            ?.forEach { it.delete() }

        val workDir = File(context.cacheDir, "fletch_video_work")
        val fmt = "best[ext=mp4][vcodec^=avc1][height<=$maxH]/best[ext=mp4][height<=$maxH]/22/18/best[ext=mp4]"
        val downloaded = runClientCascade(
            context = context,
            url = url,
            workDir = workDir,
            outputName = "video",
            formatSpec = fmt,
            stagePrefix = "Export",
            onStatus = onStatus
        )
        downloaded.copyTo(cached, overwrite = true)
        workDir.deleteRecursively()
        cached
    }

    suspend fun downloadGameplayVideo(
        context: Context,
        url: String,
        onStatus: (String) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        ensureInit(context)
        onStatus("Reading gameplay video title...")
        val meta = runCatching { fetchMetadata(context, url, onStatus) }.getOrNull()
        val cleanName = (meta?.title ?: "gameplay_${System.currentTimeMillis() % 10000}")
            .replace(Regex("[^A-Za-z0-9]+"), "_")
            .trim('_')
            .take(32)
            .ifBlank { "gameplay_${System.currentTimeMillis() % 10000}" }

        val workDir = File(context.cacheDir, "fletch_gameplay_work")
        val fmt = "bestvideo[ext=mp4][vcodec^=avc1][height<=720]/best[ext=mp4][height<=720]/18/best[ext=mp4]"
        onStatus("Downloading gameplay B-roll ($cleanName)...")
        val downloaded = runClientCascade(
            context = context,
            url = url,
            workDir = workDir,
            outputName = "gameplay",
            formatSpec = fmt,
            stagePrefix = "Gameplay",
            onStatus = onStatus
        )
        val dest = File(MediaLibrary.gameplayDir(context), "$cleanName.mp4")
        downloaded.copyTo(dest, overwrite = true)
        workDir.deleteRecursively()
        dest
    }

    private suspend fun runClientCascade(
        context: Context,
        url: String,
        workDir: File,
        outputName: String,
        formatSpec: String,
        stagePrefix: String,
        onStatus: (String) -> Unit
    ): File {
        val clients = listOf("android_vr", "android_sdkless", "ios", "tv_embedded", "default")
        val errors = mutableListOf<String>()
        var didAutoUpdate = updatedThisSession

        for ((idx, clientName) in clients.withIndex()) {
            if (idx > 0) {
                onStatus("$stagePrefix Trying YouTube $clientName client...")
            }
            val extractorArgs = if (clientName == "default") null else "youtube:player_client=$clientName"
            try {
                return executeMediaDownload(url, workDir, outputName, formatSpec, extractorArgs)
            } catch (t: Throwable) {
                if (!didAutoUpdate) {
                    didAutoUpdate = true
                    onStatus("$stagePrefix Updating yt-dlp to nightly build...")
                    runCatching { updateBinary(context) }
                    try {
                        return executeMediaDownload(url, workDir, outputName, formatSpec, extractorArgs)
                    } catch (retryErr: Throwable) {
                        errors.add("$clientName: ${shortError(retryErr)}")
                    }
                } else {
                    errors.add("$clientName: ${shortError(t)}")
                }
            }
        }

        throw IllegalStateException("Download failed:\n" + errors.takeLast(3).joinToString("\n"))
    }

    private fun executeMediaDownload(
        url: String,
        workDir: File,
        outputName: String,
        formatSpec: String,
        extractorArgs: String?
    ): File {
        if (workDir.exists()) workDir.deleteRecursively()
        workDir.mkdirs()

        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--force-ipv4")
            addOption("--no-cache-dir")
            addOption("--socket-timeout", "25")
            addOption("--retries", "3")
            addOption("--fragment-retries", "3")
            if (extractorArgs != null) {
                addOption("--extractor-args", extractorArgs)
            }
            addOption("-f", formatSpec)
            addOption("-o", "${workDir.absolutePath}/$outputName.%(ext)s")
        }
        YoutubeDL.getInstance().execute(req)

        return workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Download produced no file.")
    }

    private fun shortError(t: Throwable): String {
        val raw = t.message.orEmpty().trim()
        val errLine = raw.lines().lastOrNull { it.contains("ERROR:", ignoreCase = true) }
            ?: raw.lines().lastOrNull { it.isNotBlank() }
            ?: t.javaClass.simpleName
        return errLine.replace("ERROR:", "").trim().take(120)
    }

    private fun sha1Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }
}
