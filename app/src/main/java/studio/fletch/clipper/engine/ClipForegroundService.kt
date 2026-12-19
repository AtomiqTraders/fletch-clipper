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
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import studio.fletch.clipper.MainActivity
import studio.fletch.clipper.render.MediaLibrary
import studio.fletch.clipper.render.ThumbnailHelper
import studio.fletch.clipper.render.VideoClipRenderer
import studio.fletch.clipper.vault.KeyVault
import java.io.File
import java.util.Locale

@OptIn(UnstableApi::class)
class ClipForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                currentJob?.cancel()
                currentJob = null
                ClipJobManager.setError("Job canceled.")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_EXPORT_CLIP -> {
                startForegroundSafe("Exporting vertical clip on GPU...")
                if (currentJob?.isActive == true) return START_NOT_STICKY
                val req = ClipJobManager.pendingExport
                if (req == null) {
                    ClipJobManager.setError("Missing export request.")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                runExportJob(req)
                return START_NOT_STICKY
            }
            ACTION_DOWNLOAD_GAMEPLAY -> {
                startForegroundSafe("Downloading gameplay B-roll...")
                if (currentJob?.isActive == true) return START_NOT_STICKY
                val url = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
                if (url.isBlank()) {
                    ClipJobManager.setError("Paste a YouTube gameplay link first.")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                runGameplayDownloadJob(url)
                return START_NOT_STICKY
            }
            else -> {
                val url = intent?.getStringExtra(EXTRA_URL).orEmpty().trim()
                val brief = intent?.getStringExtra(EXTRA_BRIEF).orEmpty()
                val clipCount = intent?.getIntExtra(EXTRA_CLIP_COUNT, 3) ?: 3
                startForegroundSafe("Preparing Fletch AI pipeline...")
                if (currentJob?.isActive == true) return START_NOT_STICKY
                if (url.isBlank()) {
                    ClipJobManager.setError("Paste a YouTube link first.")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                runAnalyzeJob(url, brief, clipCount)
                return START_NOT_STICKY
            }
        }
    }

    private fun runAnalyzeJob(url: String, brief: String, clipCount: Int) {
        currentJob = serviceScope.launch {
            try {
                updateStage("analyze", 0.20f, "1/3 Reading metadata, heatmap & YT captions...")
                val (meta, ytTranscript) = YtDlpService.fetchMetadataAndCaptions(applicationContext, url) { msg ->
                    updateStage("analyze", 0.42f, msg)
                }

                val hasCaptions = ytTranscript != null && ytTranscript.segments.isNotEmpty()
                val transcript = ytTranscript ?: TranscriptResult("", emptyList(), emptyList())
                val geminiKey = runCatching { KeyVault(applicationContext).getGeminiKey() }.getOrDefault("")

                var modelUsed = "local · heatmap only"
                val hooks = if (hasCaptions && geminiKey.isNotBlank()) {
                    try {
                        updateStage("analyze", 0.72f, "2/3 Scoring top $clipCount viral hooks via Gemini...")
                        val (geminiModel, geminiHooks) = HookScorerClient.rankHooks(
                            geminiKey = geminiKey,
                            groqKey = "",
                            meta = meta,
                            transcript = transcript,
                            brief = brief,
                            clipCount = clipCount
                        )
                        modelUsed = "$geminiModel · YT captions"
                        geminiHooks
                    } catch (_: Throwable) {
                        updateStage("analyze", 0.85f, "3/3 Gemini busy — falling back to local ranker...")
                        modelUsed = "local fallback · YT captions"
                        LocalHookFinder.rankHooks(
                            meta = meta,
                            transcript = transcript,
                            brief = brief,
                            clipCount = clipCount
                        )
                    }
                } else {
                    updateStage("analyze", 0.85f, "3/3 Picking top $clipCount hooks locally...")
                    modelUsed = if (hasCaptions) "local · YT captions" else "local · heatmap only"
                    LocalHookFinder.rankHooks(
                        meta = meta,
                        transcript = transcript,
                        brief = brief,
                        clipCount = clipCount
                    )
                }

                ClipJobManager.setAnalysisComplete(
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
    }

    private fun runExportJob(req: ExportRequest) {
        currentJob = serviceScope.launch {
            try {
                val resLabel = if (req.config.highRes1080p) "1080p" else "720p"
                updateStage("export", 0.12f, "1/3 Downloading $resLabel source video (cached for all hooks)...")
                val sourceFile = YtDlpService.downloadSourceVideo(
                    context = applicationContext,
                    url = req.videoUrl,
                    highRes1080p = req.config.highRes1080p
                ) { msg ->
                    updateStage("export", 0.22f, msg)
                }

                val outTmp = File(cacheDir, "fletch_render_out.mp4")
                updateStage("export", 0.30f, "2/3 Rendering 9:16 clip + captions on GPU (0%)...")
                VideoClipRenderer.renderClip(
                    context = applicationContext,
                    sourceVideo = sourceFile,
                    startSec = req.startSec,
                    endSec = req.endSec,
                    words = req.words,
                    config = req.config,
                    outputFile = outTmp
                ) { pct ->
                    val scaled = 0.30f + (pct / 100f) * 0.62f
                    updateStage("export", scaled, "2/3 Rendering 9:16 clip + captions on GPU ($pct%)...")
                }

                updateStage("export", 0.94f, "3/3 Saving MP4 + 9:16 cover thumbnail to Gallery...")
                val slug = req.clipTitle
                    .replace(Regex("[^A-Za-z0-9]+"), "_")
                    .trim('_')
                    .take(28)
                    .ifBlank { "Fletch_Clip" }
                val baseName = "${slug}_${System.currentTimeMillis() % 10000}"

                MediaLibrary.saveMp4ToGallery(applicationContext, outTmp, "$baseName.mp4")
                ThumbnailHelper.saveCoverThumbnailToGallery(applicationContext, outTmp, baseName)
                runCatching { outTmp.delete() }

                ClipJobManager.setExportComplete(
                    "Exported $baseName.mp4 to Movies/Fletch & cover thumbnail to Pictures/Fletch!"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                ClipJobManager.setError(t.message ?: t.javaClass.simpleName)
            } finally {
                ClipJobManager.pendingExport = null
                currentJob = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun runGameplayDownloadJob(url: String) {
        currentJob = serviceScope.launch {
            try {
                updateStage("gameplay", 0.20f, "Downloading gameplay B-roll to permanent library...")
                val saved = YtDlpService.downloadGameplayVideo(applicationContext, url) { msg ->
                    updateStage("gameplay", 0.55f, msg)
                }
                ClipJobManager.setGameplayComplete(
                    "Saved ${saved.nameWithoutExtension} to Gameplay Library!"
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
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateStage(task: String, progress: Float, message: String) {
        ClipJobManager.setRunning(task, progress, message)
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
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Fletch Clipping & Export Jobs",
                NotificationManager.IMPORTANCE_LOW
            )
            ch.description = "Keeps AI hook finding, gameplay downloads, and GPU exports running"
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
        private const val ACTION_EXPORT_CLIP = "studio.fletch.clipper.ACTION_EXPORT_CLIP"
        private const val ACTION_DOWNLOAD_GAMEPLAY = "studio.fletch.clipper.ACTION_DOWNLOAD_GAMEPLAY"
        private const val ACTION_CANCEL = "studio.fletch.clipper.ACTION_CANCEL"
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_BRIEF = "extra_brief"
        private const val EXTRA_CLIP_COUNT = "extra_clip_count"

        fun startAnalyze(context: Context, url: String, brief: String, clipCount: Int) {
            val intent = Intent(context, ClipForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_BRIEF, brief)
                putExtra(EXTRA_CLIP_COUNT, clipCount)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startExport(context: Context, request: ExportRequest) {
            ClipJobManager.pendingExport = request
            val intent = Intent(context, ClipForegroundService::class.java).apply {
                action = ACTION_EXPORT_CLIP
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startGameplayDownload(context: Context, url: String) {
            val intent = Intent(context, ClipForegroundService::class.java).apply {
                action = ACTION_DOWNLOAD_GAMEPLAY
                putExtra(EXTRA_URL, url)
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
