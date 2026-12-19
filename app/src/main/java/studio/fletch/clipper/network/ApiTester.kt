package studio.fletch.clipper.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object ApiTester {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun testGroqKey(rawKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val key = rawKey.trim()
        if (key.isEmpty()) return@withContext false to "Enter a Groq key first"
        val req = Request.Builder()
            .url("https://api.groq.com/openai/v1/models")
            .addHeader("Authorization", "Bearer $key")
            .get()
            .build()
        try {
            client.newCall(req).execute().use { res ->
                when (res.code) {
                    200 -> true to "Connected (Groq Whisper + LLM ready)"
                    401 -> false to "Invalid key (HTTP 401)"
                    else -> false to "Groq returned HTTP ${res.code}"
                }
            }
        } catch (e: Exception) {
            false to "Network error: ${e.message ?: "unknown"}"
        }
    }

    suspend fun testGeminiKey(rawKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val key = rawKey.trim()
        if (key.isEmpty()) return@withContext false to "Enter a Gemini key first"
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?key=$key")
            .get()
            .build()
        try {
            client.newCall(req).execute().use { res ->
                when (res.code) {
                    200 -> true to "Connected (Gemini Flash ready)"
                    400, 403 -> false to "Invalid key (HTTP ${res.code})"
                    else -> false to "Gemini returned HTTP ${res.code}"
                }
            }
        } catch (e: Exception) {
            false to "Network error: ${e.message ?: "unknown"}"
        }
    }
}
