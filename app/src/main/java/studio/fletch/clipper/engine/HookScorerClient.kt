package studio.fletch.clipper.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

object HookScorerClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    suspend fun rankHooks(
        geminiKey: String,
        groqKey: String,
        meta: VideoMetadata,
        transcript: TranscriptResult,
        brief: String,
        clipCount: Int
    ): Pair<String, List<HookCandidate>> = withContext(Dispatchers.IO) {
        val transcriptLines = buildString {
            for (seg in transcript.segments) {
                val ts = String.format(Locale.US, "%.1f", seg.startSec)
                appendLine("[" + ts + "s] " + seg.text)
            }
        }
        val heatmapText = if (meta.heatmapPeaks.isEmpty()) {
            "None available for this video."
        } else {
            meta.heatmapPeaks.joinToString("\n") { p ->
                val s = String.format(Locale.US, "%.0f", p.startSec)
                val e = String.format(Locale.US, "%.0f", p.endSec)
                val v = String.format(Locale.US, "%.2f", p.intensity)
                "- " + formatSec(p.startSec) + " (" + s + "s to " + e + "s) — replay intensity " + v
            }
        }

        val effectiveBrief = brief.ifBlank {
            "High-retention vertical Reels/Shorts with a strong opening hook in the first 2 seconds and complete payoff."
        }
        val prompt = buildPrompt(
            title = meta.title,
            durationSec = meta.durationSec,
            heatmapText = heatmapText,
            brief = effectiveBrief,
            clipCount = clipCount,
            transcriptLines = transcriptLines
        )

        var lastError = "No AI provider succeeded"
        if (geminiKey.isNotBlank()) {
            for (model in listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-4-hydrogen")) {
                try {
                    val raw = callGemini(geminiKey, model, prompt)
                    val hooks = parseHooks(raw, meta.durationSec, clipCount)
                    if (hooks.isNotEmpty()) return@withContext model to hooks
                } catch (e: Exception) {
                    lastError = "$model: ${e.message}"
                }
            }
        }

        if (groqKey.isNotBlank()) {
            try {
                val trimmedPrompt = buildPrompt(
                    title = meta.title,
                    durationSec = meta.durationSec,
                    heatmapText = heatmapText,
                    brief = effectiveBrief,
                    clipCount = clipCount,
                    transcriptLines = transcriptLines.take(18_000)
                )
                val raw = callGroqFallback(groqKey, trimmedPrompt)
                val hooks = parseHooks(raw, meta.durationSec, clipCount)
                if (hooks.isNotEmpty()) return@withContext "groq/gpt-oss-120b" to hooks
            } catch (e: Exception) {
                lastError = "Groq fallback: ${e.message}"
            }
        }

        throw IllegalStateException("Hook scoring failed ($lastError)")
    }

    private fun buildPrompt(
        title: String,
        durationSec: Double,
        heatmapText: String,
        brief: String,
        clipCount: Int,
        transcriptLines: String
    ): String {
        val dur = String.format(Locale.US, "%.0f", durationSec)
        return """
You are an elite short-form viral video editor for TikTok, Reels, and YouTube Shorts.
Pick the top $clipCount standalone vertical clip moments from this video.

Video Title: $title
Total Duration: $dur seconds
Campaign Brief: $brief

YouTube Most Replayed Heatmap Spikes:
$heatmapText

Rules:
- Each clip must be 20 to 55 seconds long (unless the video is shorter).
- Start cleanly on a punchy sentence/hook (first 2 seconds grab attention).
- End cleanly on a punchline, reveal, or complete thought (never mid-sentence).
- Prioritize moments near heatmap spikes when they also have strong dialogue.
- Return STRICT JSON ONLY matching this exact schema:
{
  "clips": [
    {
      "title": "Short catchy clip title (max 6 words)",
      "hookLine": "Exact opening line spoken in first 2 seconds",
      "startSec": 42.5,
      "endSec": 76.0,
      "viralScore": 92,
      "reason": "1 concise sentence explaining why this moment retains viewers"
    }
  ]
}

Timestamped Transcript:
$transcriptLines
""".trimIndent()
    }

    private fun callGemini(apiKey: String, model: String, prompt: String): String {
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            ))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
                put("responseMimeType", "application/json")
            })
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}: ${raw.take(150)}")
            val root = JSONObject(raw)
            return root.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        }
    }

    private fun callGroqFallback(apiKey: String, prompt: String): String {
        val payload = JSONObject().apply {
            put("model", "openai/gpt-oss-120b")
            put("temperature", 0.3)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", prompt)
            ))
        }
        val req = Request.Builder()
            .url("https://api.groq.com/openai/v1/chat/completions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}: ${raw.take(150)}")
            val root = JSONObject(raw)
            return root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private fun parseHooks(rawText: String, maxDuration: Double, limit: Int): List<HookCandidate> {
        val fence = "`".repeat(3)
        val cleaned = rawText.trim()
            .removePrefix("${fence}json")
            .removePrefix(fence)
            .removeSuffix(fence)
            .trim()
        val startBrace = cleaned.indexOf('{')
        val endBrace = cleaned.lastIndexOf('}')
        val jsonStr = if (startBrace >= 0 && endBrace > startBrace) {
            cleaned.substring(startBrace, endBrace + 1)
        } else {
            cleaned
        }
        val obj = JSONObject(jsonStr)
        val arr = obj.optJSONArray("clips") ?: return emptyList()
        val list = mutableListOf<HookCandidate>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val s = item.optDouble("startSec", 0.0).coerceAtLeast(0.0)
            val rawEnd = item.optDouble("endSec", s + 30.0)
            val e = if (maxDuration > 0) rawEnd.coerceIn(s + 5.0, maxDuration) else rawEnd.coerceAtLeast(s + 5.0)
            list.add(
                HookCandidate(
                    rank = i + 1,
                    title = item.optString("title", "Clip #${i + 1}"),
                    hookLine = item.optString("hookLine", ""),
                    startSec = s,
                    endSec = e,
                    viralScore = item.optInt("viralScore", 80).coerceIn(1, 100),
                    reason = item.optString("reason", "")
                )
            )
        }
        return list.sortedByDescending { it.viralScore }
            .take(limit)
            .mapIndexed { idx, hook -> hook.copy(rank = idx + 1) }
    }
}
