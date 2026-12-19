package studio.fletch.clipper.render

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.suspendCancellableCoroutine
import studio.fletch.clipper.engine.TranscriptWord
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

@UnstableApi
object VideoClipRenderer {

    suspend fun renderClip(
        context: Context,
        sourceVideo: File,
        startSec: Double,
        endSec: Double,
        words: List<TranscriptWord>,
        config: ExportConfig,
        outputFile: File,
        onProgress: (Int) -> Unit
    ): File = suspendCancellableCoroutine { cont ->
        val outW = if (config.highRes1080p) 1080 else 720
        val outH = if (config.highRes1080p) 1920 else 1280
        val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
        val endMs = (endSec * 1000.0).toLong().coerceAtLeast(startMs + 2000L)
        val clipDurMs = endMs - startMs

        val gameplayFile = config.gameplayFilePath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        val useSplit = config.framingMode == FramingMode.SPLIT_SCREEN && gameplayFile != null

        val overlays = mutableListOf<TextureOverlay>()
        if (config.captionStyle != CaptionStyle.OFF) {
            overlays.add(
                CaptionOverlay(
                    words = words,
                    clipStartSec = startSec,
                    clipEndSec = endSec,
                    style = config.captionStyle,
                    frameWidth = outW,
                    isSplitScreen = useSplit
                )
            )
        }
        if (config.watermarkMode != WatermarkMode.OFF) {
            overlays.add(WatermarkOverlay(config = config, frameWidth = outW))
        }

        val composition: Composition = if (useSplit && gameplayFile != null) {
            buildSplitComposition(
                context = context,
                sourceVideo = sourceVideo,
                gameplayFile = gameplayFile,
                startMs = startMs,
                endMs = endMs,
                clipDurMs = clipDurMs,
                outW = outW,
                outH = outH,
                overlays = overlays
            )
        } else {
            buildCenterComposition(
                sourceVideo = sourceVideo,
                startMs = startMs,
                endMs = endMs,
                outW = outW,
                outH = outH,
                overlays = overlays
            )
        }

        if (outputFile.exists()) outputFile.delete()
        val mainHandler = Handler(Looper.getMainLooper())
        val progressHolder = ProgressHolder()
        var transformer: Transformer? = null
        var polling = true

        val pollRunnable = object : Runnable {
            override fun run() {
                if (!polling) return
                val t = transformer ?: return
                val state = t.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(progressHolder.progress.coerceIn(0, 99))
                }
                mainHandler.postDelayed(this, 250L)
            }
        }

        mainHandler.post {
            try {
                val t = Transformer.Builder(context.applicationContext)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            polling = false
                            mainHandler.removeCallbacks(pollRunnable)
                            onProgress(100)
                            if (cont.isActive) cont.resume(outputFile)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            polling = false
                            mainHandler.removeCallbacks(pollRunnable)
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException("GPU render failed: ${exportException.message ?: exportException.errorCodeName}")
                                )
                            }
                        }
                    })
                    .build()
                transformer = t
                t.start(composition, outputFile.absolutePath)
                mainHandler.postDelayed(pollRunnable, 250L)
            } catch (e: Throwable) {
                polling = false
                if (cont.isActive) cont.resumeWithException(e)
            }
        }

        cont.invokeOnCancellation {
            polling = false
            mainHandler.post {
                mainHandler.removeCallbacks(pollRunnable)
                runCatching { transformer?.cancel() }
            }
        }
    }

    private fun buildCenterComposition(
        sourceVideo: File,
        startMs: Long,
        endMs: Long,
        outW: Int,
        outH: Int,
        overlays: List<TextureOverlay>
    ): Composition {
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(sourceVideo))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
            .build()

        val videoEffects = mutableListOf<Effect>(
            Presentation.createForWidthAndHeight(
                outW,
                outH,
                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            )
        )
        if (overlays.isNotEmpty()) {
            videoEffects.add(OverlayEffect(overlays))
        }

        val edited = EditedMediaItem.Builder(mediaItem)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        return Composition.Builder(listOf(EditedMediaItemSequence(listOf(edited)))).build()
    }

    private fun buildSplitComposition(
        context: Context,
        sourceVideo: File,
        gameplayFile: File,
        startMs: Long,
        endMs: Long,
        clipDurMs: Long,
        outW: Int,
        outH: Int,
        overlays: List<TextureOverlay>
    ): Composition {
        val halfH = outH / 2

        val mainItem = MediaItem.Builder()
            .setUri(Uri.fromFile(sourceVideo))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
            .build()

        val mainEdited = EditedMediaItem.Builder(mainItem)
            .setEffects(
                Effects(
                    emptyList(),
                    listOf(
                        Presentation.createForWidthAndHeight(
                            outW,
                            halfH,
                            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        )
                    )
                )
            )
            .build()

        // Start with the user's selected gameplay file, then switch through other saved gameplay files
        val selectedDurMs = (MediaLibrary.getVideoDurationSec(gameplayFile) * 1000.0).toLong()
            .coerceAtLeast(3_000L)
        val otherClips = MediaLibrary.listGameplayAssets(context)
            .filter {
                it.file.absolutePath != gameplayFile.absolutePath &&
                    it.file.exists() &&
                    it.file.length() > 0L &&
                    it.durationSec >= 2.0
            }
            .map { it.file to (it.durationSec * 1000.0).toLong() }
            .shuffled()

        val playlist = listOf(gameplayFile to selectedDurMs) + otherClips
        val gameplayItems = mutableListOf<EditedMediaItem>()
        var remaining = clipDurMs
        var idx = 0

        while (remaining > 0L && idx < 20) {
            if (remaining < 250L && gameplayItems.isNotEmpty()) break

            val (clipFile, clipLenMs) = playlist[idx % playlist.size]
            val segLen = minOf(remaining, clipLenMs)
            val sliceStart = if (clipLenMs >= segLen + 1_000L) {
                val minStart = if (clipLenMs > segLen + 5_000L) 3_000L else 0L
                val maxStart = (clipLenMs - segLen).coerceAtLeast(minStart + 1L)
                Random.nextLong(minStart, maxStart)
            } else {
                0L
            }

            val gpItem = MediaItem.Builder()
                .setUri(Uri.fromFile(clipFile))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(sliceStart)
                        .setEndPositionMs(sliceStart + segLen)
                        .build()
                )
                .build()

            val gameplayScale = Presentation.createForWidthAndHeight(
                outW,
                halfH,
                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            )

            gameplayItems.add(
                EditedMediaItem.Builder(gpItem)
                    .setRemoveAudio(true)
                    .setEffects(Effects(emptyList(), listOf(gameplayScale)))
                    .build()
            )
            remaining -= segLen
            idx++
        }

        val compositorSettings = object : VideoCompositorSettings {
            override fun getOutputSize(inputSizes: List<Size>): Size = Size(outW, outH)

            override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
                val yAnchor = if (inputId == 0) 0.5f else -0.5f
                return StaticOverlaySettings.Builder()
                    .setBackgroundFrameAnchor(0f, yAnchor)
                    .setOverlayFrameAnchor(0f, 0f)
                    .build()
            }
        }

        val globalEffects = if (overlays.isNotEmpty()) {
            Effects(emptyList(), listOf(OverlayEffect(overlays)))
        } else {
            Effects.EMPTY
        }

        return Composition.Builder(
            listOf(
                EditedMediaItemSequence(listOf(mainEdited)),
                EditedMediaItemSequence(gameplayItems)
            )
        )
            .setVideoCompositorSettings(compositorSettings)
            .setEffects(globalEffects)
            .build()
    }
}
