package studio.fletch.clipper.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import studio.fletch.clipper.MainActivity
import studio.fletch.clipper.vault.KeyVault
import java.util.Locale

class ClipForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            currentJob?.cancel()
            currentJob = null
            ClipJobManager.setError("Analysis canceled.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val url = intent?.getStringExtra(EXTRA_URL).orEmpty().trim()
        val brief = intent?.getStringExtra(EXTRA_BRIEF).orEmpty()
        val clipCount = intent?.getIntExtra(EXTRA_CLIP_COUNT, 3) ?: 3

        startForegroundSafe("Preparing Fletch AI pipeline...")

        if (currentJob?.isActive == true) {
            return START_NOT_STICKY
        }

        if (url.isBlank()) {
            ClipJobManager.setError("Paste a YouTube link first.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        currentJob = serviceScope.launch {
            try {
                val vault = KeyVault(applicationContext)
                val groqKey = vault.getGroqKey()
                val geminiKey = vault.getGeminiKey()
                if (groqKey.isBlank() || geminiKey.isBlank()) {
                    throw IllegalStateException("Add both Groq and Gemini keys in the Vault tab first.")
                }

                updateStage(0.15f, "1/4 Reading video metadata & YouTube replay heatmap...")
                val meta = YtDlpService.fetchMetadata(applicationContext, url) { msg ->
                    updateStage(0.22f, msg)
                }

                updateStage(0.40f, "2/4 Pulling lightweight audio (${meta.title.take(28)})...")
                val audioFile = YtDlpService.downloadAudio(applicationContext, url) { msg ->
                    updateStage(0.50f, msg)
                }

                val mb = String.format(Locale.US, "%.1f", audioFile.length() / (1024.0 * 1024.0))
                updateStage(0.70f, "3/4 Transcribing ${mb}MB audio via Groq Whisper...")
                val transcript = GroqWhisperClient.transcribe(groqKey, audioFile) { p, msg -> updateStage(p, msg) }

                updateStage(0.88f, "4/4 Scoring top $clipCount viral hooks via Gemini...")
                val (modelUsed, hooks) = HookScorerClient.rankHooks(
                    geminiKey = geminiKey,
                    groqKey = groqKey,
                    meta = meta,
                    transcript = transcript,
                    brief = brief,
                    clipCount = clipCount
                )

                ClipJobManager.setComplete(
                    AnalysisResult(
                        videoTitle = meta.title,
                        durationSec = meta.durationSec,
                        videoUrl = url,
                        heatmapPeaksCount = meta.heatmapPeaks.size,
                        wordCount = transcript.words.size,
                        modelUsed = modelUsed,
                        hooks = hooks,
                        transcript = transcript
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                ClipJobManager.setError(t.message ?: t.javaClass.simpleName)
            } finally {
                currentJob = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateStage(progress: Float, message: String) {
        ClipJobManager.setRunning(progress, message)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(message))
    }

    private fun startForegroundSafe(message: String) {
        val notification = buildNotification(message)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Fletch Clipping Jobs",
                NotificationManager.IMPORTANCE_LOW
            )
            ch.description = "Keeps YouTube extraction and AI hook scoring running in the background"
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Fletch Clipper")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "fletch_clip_jobs"
        private const val NOTIF_ID = 4101
        private const val ACTION_START = "studio.fletch.clipper.ACTION_START"
        private const val ACTION_CANCEL = "studio.fletch.clipper.ACTION_CANCEL"
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_BRIEF = "extra_brief"
        private const val EXTRA_CLIP_COUNT = "extra_clip_count"

        fun start(context: Context, url: String, brief: String, clipCount: Int) {
            val intent = Intent(context, ClipForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_BRIEF, brief)
                putExtra(EXTRA_CLIP_COUNT, clipCount)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, ClipForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
