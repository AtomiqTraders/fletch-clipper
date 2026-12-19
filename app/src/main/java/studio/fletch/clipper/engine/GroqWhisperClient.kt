package studio.fletch.clipper.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object GroqWhisperClient {
    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            return if (v4.isNotEmpty()) v4 else all
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(ipv4FirstDns)
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(210, TimeUnit.SECONDS)
        .build()

    private class CountingFileRequestBody(
        private val file: File,
        private val contentType: MediaType,
        private val onProgress: (Int) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType = contentType
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length().coerceAtLeast(1L)
            val buffer = ByteArray(16 * 1024)
            var uploaded = 0L
            var lastPct = -1
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    uploaded += read
                    val pct = ((uploaded * 100L) / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct && (pct - lastPct >= 3 || pct == 100)) {
                        lastPct = pct
                        onProgress(pct)
                    }
                }
            }
        }
    }

    suspend fun transcribe(
        apiKey: String,
        audioFile: File,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): TranscriptResult = withContext(Dispatchers.IO) {
        val ext = audioFile.extension.lowercase()
        val (uploadName, mime) = when (ext) {
            "m4a", "mp4" -> "audio.$ext" to "audio/mp4"
            "webm" -> "audio.webm" to "audio/webm"
            "ogg", "opus" -> "audio.ogg" to "audio/ogg"
            "mp3" -> "audio.mp3" to "audio/mpeg"
            "wav" -> "audio.wav" to "audio/wav"
            "flac" -> "audio.flac" to "audio/flac"
            else -> audioFile.name to "application/octet-stream"
        }

        val mb = String.format(Locale.US, "%.1f", audioFile.length() / (1024.0 * 1024.0))
        var lastPct = 0
        var lastErr: Throwable? = null

        for (attempt in 1..2) {
            try {
                lastPct = 0
                val prefix = if (attempt == 1) "3/4" else "3/4 Retry"
                onProgress(0.56f, "$prefix Uploading ${mb}MB audio to Groq (0%)...")

                val fileBody = CountingFileRequestBody(audioFile, mime.toMediaType()) { pct ->
                    lastPct = pct
                    if (pct < 100) {
                        val p = 0.56f + (pct / 100f) * 0.22f
                        onProgress(p, "$prefix Uploading ${mb}MB audio to Groq ($pct%)...")
                    } else {
                        onProgress(0.80f, "3/4 Uploaded ${mb}MB — waiting for Groq Whisper...")
                    }
                }

                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", uploadName, fileBody)
                    .addFormDataPart("model", "whisper-large-v3-turbo")
                    .addFormDataPart("response_format", "verbose_json")
                    .addFormDataPart("timestamp_granularities[]", "segment")
                    .addFormDataPart("timestamp_granularities[]", "word")
                    .build()

                val req = Request.Builder()
                    .url("https://api.groq.com/openai/v1/audio/transcriptions")
                    .addHeader("Authorization", "Bearer ${apiKey.trim()}")
                    .post(body)
                    .build()

                val raw = executeCancellable(req)
                return@withContext parseTranscript(raw)
            } catch (e: IOException) {
                lastErr = e
                if (attempt == 1) {
                    onProgress(0.56f, "3/4 Connection timed out at $lastPct% — retrying...")
                    delay(2000L)
                }
            }
        }

        throw IllegalStateException(
            "Groq Whisper timed out at $lastPct% (${mb}MB upload): ${lastErr?.message ?: "network timeout"}"
        )
    }

    private fun parseTranscript(raw: String): TranscriptResult {
        val json = JSONObject(raw)
        val fullText = json.optString("text", "")

        val segments = mutableListOf<TranscriptSegment>()
        val segArr = json.optJSONArray("segments")
        if (segArr != null) {
            for (i in 0 until segArr.length()) {
                val s = segArr.optJSONObject(i) ?: continue
                val txt = s.optString("text", "").trim()
                if (txt.isNotEmpty()) {
                    segments.add(
                        TranscriptSegment(
                            startSec = s.optDouble("start", 0.0),
                            endSec = s.optDouble("end", 0.0),
                            text = txt
                        )
                    )
                }
            }
        }

        val words = mutableListOf<TranscriptWord>()
        val wordArr = json.optJSONArray("words")
        if (wordArr != null) {
            for (i in 0 until wordArr.length()) {
                val w = wordArr.optJSONObject(i) ?: continue
                val token = w.optString("word", "").trim()
                if (token.isNotEmpty()) {
                    words.add(
                        TranscriptWord(
                            word = token,
                            startSec = w.optDouble("start", 0.0),
                            endSec = w.optDouble("end", 0.0)
                        )
                    )
                }
            }
        }

        return TranscriptResult(fullText = fullText, segments = segments, words = words)
    }

    private suspend fun executeCancellable(req: Request): String =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val raw = res.body?.string().orEmpty()
                        if (!res.isSuccessful) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException("Groq Whisper HTTP ${res.code}: ${raw.take(180)}")
                                )
                            }
                        } else if (cont.isActive) {
                            cont.resume(raw)
                        }
                    }
                }
            })
        }
}
