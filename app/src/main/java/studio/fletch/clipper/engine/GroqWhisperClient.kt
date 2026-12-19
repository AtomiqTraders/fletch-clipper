package studio.fletch.clipper.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object GroqWhisperClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    suspend fun transcribe(apiKey: String, audioFile: File): TranscriptResult = withContext(Dispatchers.IO) {
        val mime = when (audioFile.extension.lowercase()) {
            "m4a", "mp4" -> "audio/mp4"
            "webm" -> "audio/webm"
            "ogg", "opus" -> "audio/ogg"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody(mime.toMediaType()))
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

        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IllegalStateException("Groq Whisper HTTP ${res.code}:${raw.take(180)}")
            }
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

            TranscriptResult(fullText = fullText, segments = segments, words = words)
        }
    }
}
