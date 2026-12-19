package studio.fletch.clipper.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.StaticOverlaySettings
import studio.fletch.clipper.engine.TranscriptWord

@UnstableApi
class CaptionOverlay(
    words: List<TranscriptWord>,
    clipStartSec: Double,
    clipEndSec: Double,
    private val style: CaptionStyle,
    private val frameWidth: Int,
    private val isSplitScreen: Boolean
) : BitmapOverlay() {

    private data class WordCue(val text: String, val startUs: Long, val endUs: Long)
    private data class WordGroup(val words: List<WordCue>, val startUs: Long, val endUs: Long)

    private val groups: List<WordGroup>
    private val bmpWidth = (frameWidth * 0.92f).toInt().coerceAtLeast(320)
    private val bmpHeight = (frameWidth * 0.24f).toInt().coerceAtLeast(120)
    private val emptyBitmap: Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

    private var lastCacheKey: String = ""
    private var cachedBitmap: Bitmap = emptyBitmap

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
        textAlign = Paint.Align.LEFT
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 14, 14, 22)
    }

    init {
        val clipped = words
            .filter { it.endSec >= clipStartSec && it.startSec <= clipEndSec }
            .map { w ->
                val relStart = ((w.startSec - clipStartSec).coerceAtLeast(0.0) * 1_000_000.0).toLong()
                val relEnd = ((w.endSec - clipStartSec).coerceAtLeast(0.05) * 1_000_000.0).toLong()
                val clean = if (style == CaptionStyle.CLEAN_PILL) w.word.trim() else w.word.trim().uppercase()
                WordCue(clean, relStart, maxOf(relEnd, relStart + 80_000L))
            }
            .filter { it.text.isNotEmpty() }

        val chunkSize = when (style) {
            CaptionStyle.ONE_WORD -> 1
            CaptionStyle.VIRAL_POP -> 3
            CaptionStyle.CLEAN_PILL -> 5
            CaptionStyle.OFF -> 1
        }

        groups = clipped.chunked(chunkSize).map { chunk ->
            WordGroup(
                words = chunk,
                startUs = chunk.first().startUs,
                endUs = chunk.last().endUs + 150_000L
            )
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (style == CaptionStyle.OFF || groups.isEmpty()) return emptyBitmap

        val groupIdx = groups.indexOfFirst {
            presentationTimeUs in it.startUs..it.endUs
        }
        if (groupIdx < 0) {
            lastCacheKey = "empty"
            return emptyBitmap
        }

        val group = groups[groupIdx]
        val activeWordIdx = group.words.indexOfLast { presentationTimeUs >= it.startUs }
            .coerceAtLeast(0)
        val key = "$groupIdx:$activeWordIdx"
        if (key == lastCacheKey) return cachedBitmap

        val bmp = Bitmap.createBitmap(bmpWidth, bmpHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawGroup(canvas, group.words, activeWordIdx)

        lastCacheKey = key
        cachedBitmap = bmp
        return bmp
    }

    private fun drawGroup(canvas: Canvas, cues: List<WordCue>, activeIdx: Int) {
        val baseSize = when (style) {
            CaptionStyle.ONE_WORD -> frameWidth * 0.105f
            CaptionStyle.VIRAL_POP -> frameWidth * 0.072f
            CaptionStyle.CLEAN_PILL -> frameWidth * 0.052f
            CaptionStyle.OFF -> frameWidth * 0.06f
        }
        fillPaint.textSize = baseSize
        strokePaint.textSize = baseSize
        strokePaint.strokeWidth = baseSize * 0.20f

        val spaceW = fillPaint.measureText(" ")
        val widths = cues.map { fillPaint.measureText(it.text) }
        val totalW = widths.sum() + spaceW * (cues.size - 1).coerceAtLeast(0)

        // Shrink slightly if line is wider than bitmap
        if (totalW > bmpWidth * 0.90f && totalW > 0f) {
            val factor = (bmpWidth * 0.90f) / totalW
            fillPaint.textSize = baseSize * factor
            strokePaint.textSize = baseSize * factor
            strokePaint.strokeWidth = (baseSize * factor) * 0.20f
        }

        val finalSpace = fillPaint.measureText(" ")
        val finalWidths = cues.map { fillPaint.measureText(it.text) }
        val finalTotalW = finalWidths.sum() + finalSpace * (cues.size - 1).coerceAtLeast(0)

        var x = (bmpWidth - finalTotalW) / 2f
        val fm = fillPaint.fontMetrics
        val baseline = (bmpHeight - (fm.ascent + fm.descent)) / 2f

        if (style == CaptionStyle.CLEAN_PILL) {
            val padX = 28f
            val padY = 18f
            val rect = RectF(
                x - padX,
                baseline + fm.ascent - padY,
                x + finalTotalW + padX,
                baseline + fm.descent + padY
            )
            canvas.drawRoundRect(rect, 24f, 24f, pillPaint)
        }

        cues.forEachIndexed { idx, cue ->
            val isActive = idx == activeIdx
            if (style != CaptionStyle.CLEAN_PILL) {
                canvas.drawText(cue.text, x, baseline, strokePaint)
            }
            fillPaint.color = when {
                style == CaptionStyle.VIRAL_POP && isActive -> Color.parseColor("#FACC15")
                style == CaptionStyle.ONE_WORD -> Color.parseColor("#FACC15")
                else -> Color.WHITE
            }
            canvas.drawText(cue.text, x, baseline, fillPaint)
            x += finalWidths[idx] + finalSpace
        }
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        // Center seam for Split Screen, lower safe-zone for 9:16 Center
        val anchorY = if (isSplitScreen) 0.0f else -0.44f
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, anchorY)
            .setOverlayFrameAnchor(0f, 0f)
            .build()
    }
}
