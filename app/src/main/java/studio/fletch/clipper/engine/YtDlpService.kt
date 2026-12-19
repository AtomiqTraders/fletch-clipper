package studio.fletch.clipper.engine

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import studio.fletch.clipper.render.MediaLibrary
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object YtDlpService {
    @Volatile
    private var initialized = false

    @Volatile
    private var updatedThisSession = false

    private val ipv4Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            return if (v4.isNotEmpty()) v4 else all
        }
    }

    private val captionClient = OkHttpClient.Builder()
        .dns(ipv4Dns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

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
        val json = fetchRawInfoJson(context, url, onStatus)
        parseMetadata(json)
    }

    suspend fun fetchMetadataAndCaptions(
        context: Context,
        url: String,
        onStatus: (String) -> Unit = {}
    ): Pair<VideoMetadata, TranscriptResult?> = withContext(Dispatchers.IO) {
        val json = fetchRawInfoJson(context, url, onStatus)
        val meta = parseMetadata(json)

        onStatus("1/3 Grabbing tiny YouTube caption track (~50KB)...")
        val captionUrlAndExt = pickBestCaptionTrack(json)
        var transcript: TranscriptResult? = null

        if (captionUrlAndExt != null) {
            val (capUrl, ext) = captionUrlAndExt
            val rawCap = runCatching { downloadCaptionText(capUrl) }.getOrNull()
            if (!rawCap.isNullOrBlank()) {
                transcript = if (ext == "json3" || rawCap.trimStart().startsWith("{")) {
                    parseJson3(rawCap)
                } else {
                    parseVtt(rawCap)
                }
            }
        }

        if (transcript == null || transcript.words.isEmpty()) {
            transcript = runCatching { downloadCaptionsViaYtDlp(context, url) }.getOrNull()
        }

        meta to transcript
    }

    private suspend fun fetchRawInfoJson(
        context: Context,
        url: String,
        onStatus: (String) -> Unit
    ): JSONObject {
        ensureInit(context)
        return try {
            runFetchInfoJson(url, null)
        } catch (_: Throwable) {
            if (!updatedThisSession) {
                onStatus("1/3 Updating yt-dlp (nightly) and retrying metadata...")
                runCatching { updateBinary(context) }
                try {
                    return runFetchInfoJson(url, null)
                } catch (_: Throwable) {
                    // Fall through to android_vr client
                }
            }
            onStatus("1/3 Retrying metadata via Android VR client...")
            runFetchInfoJson(url, "youtube:player_client=android_vr")
        }
    }

    private fun runFetchInfoJson(url: String, extractorArgs: String?): JSONObject {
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
        return JSONObject(raw.substring(startIdx, endIdx + 1))
    }

    private fun parseMetadata(json: JSONObject): VideoMetadata {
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

    private fun pickBestCaptionTrack(infoJson: JSONObject): Pair<String, String>? {
        val videoLang = infoJson.optString("language", "").trim()
        val preferredLangs = buildList {
            if (videoLang.isNotBlank()) {
                add("$videoLang-orig")
                add(videoLang)
            }
            add("en-orig")
            add("en")
            add("en-US")
            add("en-GB")
            add("hi-orig")
            add("hi")
        }.distinct()

        // Prefer manual subtitles first, then automatic_captions (which include word-level tOffsetMs)
        val containers = listOfNotNull(
            infoJson.optJSONObject("automatic_captions"),
            infoJson.optJSONObject("subtitles")
        )

        for (container in containers) {
            val keys = mutableListOf<String>()
            val it = container.keys()
            while (it.hasNext()) keys.add(it.next())
            if (keys.isEmpty()) continue

            val origKey = keys.firstOrNull { it.endsWith("-orig") }
            val chosenLang = preferredLangs.firstOrNull { container.has(it) }
                ?: origKey
                ?: keys.firstOrNull { it.startsWith("en") }
                ?: keys.first()

            val formats = container.optJSONArray(chosenLang) ?: continue
            extractUrlForExt(formats, "json3")?.let { return it to "json3" }
            extractUrlForExt(formats, "vtt")?.let { return it to "vtt" }
        }
        return null
    }

    private fun extractUrlForExt(formats: JSONArray, wantedExt: String): String? {
        for (i in 0 until formats.length()) {
            val item = formats.optJSONObject(i) ?: continue
            if (item.optString("ext", "").equals(wantedExt, ignoreCase = true)) {
                val u = item.optString("url", "")
                if (u.startsWith("http")) return u
            }
        }
        return null
    }

    private fun downloadCaptionText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            .get()
            .build()
        captionClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("Caption HTTP ${res.code}")
            return res.body?.string().orEmpty()
        }
    }

    private fun downloadCaptionsViaYtDlp(context: Context, url: String): TranscriptResult? {
        val subDir = File(context.cacheDir, "fletch_subs_work")
        if (subDir.exists()) subDir.deleteRecursively()
        subDir.mkdirs()

        val req = YoutubeDLRequest(url.trim()).apply {
            addOption("--skip-download")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--force-ipv4")
            addOption("--write-auto-subs")
            addOption("--write-subs")
            addOption("--sub-langs", "en.*,en,hi.*")
            addOption("--sub-format", "json3/vtt")
            addOption("--socket-timeout", "15")
            addOption("-o", "${subDir.absolutePath}/sub.%(ext)s")
        }
        YoutubeDL.getInstance().execute(req)

        val file = subDir.listFiles()
            ?.filter { it.isFile && it.length() > 20L }
            ?.sortedByDescending { it.extension.equals("json3", ignoreCase = true) }
            ?.firstOrNull() ?: return null

        val raw = file.readText()
        subDir.deleteRecursively()
        return if (file.extension.equals("json3", ignoreCase = true)) {
            parseJson3(raw)
        } else {
            parseVtt(raw)
        }
    }

    private fun parseJson3(raw: String): TranscriptResult? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val events = root.optJSONArray("events") ?: return null

        val segments = mutableListOf<TranscriptSegment>()
        val words = mutableListOf<TranscriptWord>()
        val fullBuilder = StringBuilder()

        for (i in 0 until events.length()) {
            val ev = events.optJSONObject(i) ?: continue
            val tStartMs = ev.optLong("tStartMs", -1L)
            if (tStartMs < 0L) continue
            val dDurMs = ev.optLong("dDurationMs", 2500L).coerceAtLeast(200L)
            val segs = ev.optJSONArray("segs") ?: continue

            val nextStartMs = if (i + 1 < events.length()) {
                events.optJSONObject(i + 1)?.optLong("tStartMs", -1L) ?: -1L
            } else -1L
            val evEndMs = if (nextStartMs > tStartMs) {
                minOf(tStartMs + dDurMs, nextStartMs)
            } else {
                tStartMs + dDurMs
            }.coerceAtLeast(tStartMs + 200L)

            val segTextBuilder = StringBuilder()
            val rawSegTokens = mutableListOf<Pair<String, Long>>()

            for (j in 0 until segs.length()) {
                val s = segs.optJSONObject(j) ?: continue
                val text = s.optString("utf8", "")
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (text.isEmpty() || (text.startsWith("[") && text.endsWith("]"))) continue

                val offsetMs = s.optLong("tOffsetMs", -1L)
                val segStartMs = if (offsetMs >= 0L) tStartMs + offsetMs else -1L
                if (segTextBuilder.isNotEmpty()) segTextBuilder.append(' ')
                segTextBuilder.append(text)
                rawSegTokens.add(text to segStartMs)
            }

            val lineText = segTextBuilder.toString().trim()
            if (lineText.isEmpty()) continue

            val segStartSec = tStartMs / 1000.0
            val segEndSec = evEndMs / 1000.0
            segments.add(TranscriptSegment(segStartSec, segEndSec, lineText))
            if (fullBuilder.isNotEmpty()) fullBuilder.append(' ')
            fullBuilder.append(lineText)

            val hasOffsets = rawSegTokens.any { it.second >= 0L }
            if (hasOffsets) {
                for (k in rawSegTokens.indices) {
                    val (chunkText, chunkStartMs) = rawSegTokens[k]
                    val actualStartMs = if (chunkStartMs >= 0L) chunkStartMs else tStartMs
                    val nextMs = rawSegTokens.drop(k + 1).firstOrNull { it.second > actualStartMs }?.second ?: evEndMs
                    val chunkEndMs = minOf(nextMs, actualStartMs + 1500L).coerceAtLeast(actualStartMs + 90L)
                    val tokens = chunkText.split(Regex("\\s+")).filter { it.isNotBlank() }
                    val stepMs = ((chunkEndMs - actualStartMs).toDouble() / tokens.size.coerceAtLeast(1))
                    tokens.forEachIndexed { ti, tok ->
                        val ws = (actualStartMs + ti * stepMs) / 1000.0
                        val we = (actualStartMs + (ti + 1) * stepMs) / 1000.0
                        words.add(TranscriptWord(tok, ws, maxOf(we, ws + 0.08)))
                    }
                }
            } else {
                val tokens = lineText.split(Regex("\\s+")).filter { it.isNotBlank() }
                val stepSec = ((segEndSec - segStartSec) / tokens.size.coerceAtLeast(1)).coerceIn(0.10, 0.55)
                tokens.forEachIndexed { ti, tok ->
                    val ws = segStartSec + ti * stepSec
                    val we = minOf(segEndSec, ws + stepSec)
                    words.add(TranscriptWord(tok, ws, maxOf(we, ws + 0.08)))
                }
            }
        }

        if (segments.isEmpty()) return null
        return TranscriptResult(fullText = fullBuilder.toString(), segments = segments, words = words)
    }

    private fun parseVtt(raw: String): TranscriptResult? {
        val segments = mutableListOf<TranscriptSegment>()
        val words = mutableListOf<TranscriptWord>()
        val fullBuilder = StringBuilder()
        val timeRegex = Regex("""(\d{1,2}:)?\d{2}:\d{2}\.\d{3}\s*-->\s*(\d{1,2}:)?\d{2}:\d{2}\.\d{3}""")
        val lines = raw.lines()
        var idx = 0

        while (idx < lines.size) {
            val line = lines[idx].trim()
            if (timeRegex.containsMatchIn(line)) {
                val parts = line.split("-->")
                val startSec = parseVttTimestamp(parts[0].trim())
                val endSec = parseVttTimestamp(parts[1].trim().substringBefore(" "))
                idx++
                val textLines = mutableListOf<String>()
                while (idx < lines.size && lines[idx].isNotBlank()) {
                    val cleaned = lines[idx]
                        .replace(Regex("<[^>]+>"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (cleaned.isNotEmpty() && !(cleaned.startsWith("[") && cleaned.endsWith("]"))) {
                        textLines.add(cleaned)
                    }
                    idx++
                }
                val text = textLines.joinToString(" ").trim()
                if (text.isNotEmpty() && segments.lastOrNull()?.text != text) {
                    val safeEnd = maxOf(endSec, startSec + 0.4)
                    segments.add(TranscriptSegment(startSec, safeEnd, text))
                    if (fullBuilder.isNotEmpty()) fullBuilder.append(' ')
                    fullBuilder.append(text)

                    val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
                    val step = ((safeEnd - startSec) / tokens.size.coerceAtLeast(1)).coerceIn(0.10, 0.55)
                    tokens.forEachIndexed { ti, tok ->
                        val ws = startSec + ti * step
                        words.add(TranscriptWord(tok, ws, minOf(safeEnd, ws + step)))
                    }
                }
            } else {
                idx++
            }
        }

        if (segments.isEmpty()) return null
        return TranscriptResult(fullText = fullBuilder.toString(), segments = segments, words = words)
    }

    private fun parseVttTimestamp(ts: String): Double {
        val parts = ts.split(":")
        return when (parts.size) {
            3 -> (parts[0].toDoubleOrNull() ?: 0.0) * 3600.0 +
                (parts[1].toDoubleOrNull() ?: 0.0) * 60.0 +
                (parts[2].toDoubleOrNull() ?: 0.0)
            2 -> (parts[0].toDoubleOrNull() ?: 0.0) * 60.0 +
                (parts[1].toDoubleOrNull() ?: 0.0)
            else -> 0.0
        }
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
            stagePrefix = "2/3",
            onStatus = onStatus
        )
        if (file.length() > 24_800_000L) {
            val mb = file.length() / (1024 * 1024)
            throw IllegalStateException("Audio is ${mb}MB (Groq Whisper free cap is 25MB).")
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
