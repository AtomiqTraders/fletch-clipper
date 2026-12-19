package studio.fletch.clipper.engine

import kotlin.math.abs

object LocalHookFinder {

    private val hookTriggers = listOf(
        "why ", "how ", "never ", "stop ", "wait ", "secret", "truth",
        "crazy", "insane", "actually", "mistake", "biggest", "nobody",
        "listen", "imagine", "what if", "literally", "million", "billion",
        "dollar", "$", "%", "?", "!", "bro ", "kyu", "kaise", "bhai", "sach"
    )

    fun rankHooks(
        meta: VideoMetadata,
        transcript: TranscriptResult,
        brief: String,
        clipCount: Int
    ): List<HookCandidate> {
        val targetCount = clipCount.coerceIn(1, 8)
        val totalDur = meta.durationSec.takeIf { it > 0.0 }
            ?: transcript.segments.lastOrNull()?.endSec
            ?: 60.0

        if (totalDur <= 50.0) {
            val end = totalDur.coerceAtLeast(5.0)
            val opening = firstWordsInWindow(transcript, 0.0, end)
            return listOf(
                HookCandidate(
                    rank = 1,
                    title = makeTitle(opening, meta.title.take(36)),
                    hookLine = opening.ifBlank { meta.title },
                    startSec = 0.0,
                    endSec = end,
                    viralScore = 90,
                    reason = "Full short clip ready for vertical export (0 AI)."
                )
            )
        }

        val briefKeywords = brief.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 }
            .distinct()

        val selected = mutableListOf<HookCandidate>()

        // 1. Prioritize real YouTube "Most Replayed" heatmap spikes
        for (peak in meta.heatmapPeaks.sortedByDescending { it.intensity }) {
            if (selected.size >= targetCount) break
            val rawStart = (peak.startSec - 4.0).coerceAtLeast(0.0)
            val (startSec, endSec) = snapWindow(rawStart, 36.0, totalDur, transcript.segments)
            if (overlapsAny(startSec, endSec, selected)) continue

            val opening = firstWordsInWindow(transcript, startSec, endSec)
            val pct = (peak.intensity * 100.0).toInt().coerceIn(50, 100)
            val score = (78 + (peak.intensity * 19.0).toInt()).coerceIn(78, 97)
            selected.add(
                HookCandidate(
                    rank = selected.size + 1,
                    title = makeTitle(opening, "Replay Peak #${selected.size + 1}"),
                    hookLine = opening.ifBlank { "High-replay moment at ${formatSec(startSec)}" },
                    startSec = startSec,
                    endSec = endSec,
                    viralScore = score,
                    reason = "YouTube Most Replayed spike ($pct% replay intensity) · local offline rank."
                )
            )
        }

        // 2. Score sliding transcript windows locally to fill remaining slots
        if (selected.size < targetCount && transcript.segments.isNotEmpty()) {
            data class ScoredWindow(
                val startSec: Double,
                val endSec: Double,
                val score: Int,
                val hookLine: String,
                val reason: String
            )

            val segs = transcript.segments
            val candidates = mutableListOf<ScoredWindow>()
            var lastCheckedStart = -100.0

            for (i in segs.indices) {
                val winStart = segs[i].startSec
                if (winStart - lastCheckedStart < 8.0) continue
                if (totalDur - winStart < 18.0) break
                lastCheckedStart = winStart

                var j = i
                while (j + 1 < segs.size && segs[j].endSec - winStart < 34.0) {
                    j++
                }
                val winEnd = segs[j].endSec.coerceIn(
                    (winStart + 18.0).coerceAtMost(totalDur),
                    (winStart + 46.0).coerceAtMost(totalDur)
                )
                val dur = (winEnd - winStart).coerceAtLeast(1.0)
                if (dur < 15.0) continue

                val windowText = (i..j).joinToString(" ") { segs[it].text }.trim()
                val openingText = (i..minOf(i + 2, j)).joinToString(" ") { segs[it].text }.trim()
                val lowerOpen = openingText.lowercase()
                val lowerAll = windowText.lowercase()
                val wordCount = windowText.split(Regex("\\s+")).count { it.isNotBlank() }
                val wps = wordCount / dur

                var score = 70
                val reasons = mutableListOf<String>()

                val triggerHits = hookTriggers.count { lowerOpen.contains(it) }
                if (triggerHits > 0) {
                    score += minOf(triggerHits * 6, 14)
                    reasons.add("strong opening hook")
                }

                if (wps in 2.3..4.8) {
                    score += 7
                    reasons.add("fast spoken pacing")
                }

                val punctHits = windowText.count { it == '?' || it == '!' }
                if (punctHits >= 2) {
                    score += minOf(punctHits * 2, 6)
                    reasons.add("high energy")
                }

                if (briefKeywords.isNotEmpty()) {
                    val kwHits = briefKeywords.count { lowerAll.contains(it) }
                    if (kwHits > 0) {
                        score += minOf(kwHits * 8, 16)
                        reasons.add("matches brief")
                    }
                }

                // Avoid boring subscribe outros
                if (winEnd > totalDur - 15.0) {
                    score -= 14
                }

                candidates.add(
                    ScoredWindow(
                        startSec = winStart,
                        endSec = winEnd,
                        score = score.coerceIn(60, 95),
                        hookLine = openingText.take(120),
                        reason = if (reasons.isEmpty()) {
                            "Clean self-contained dialogue block · local offline rank."
                        } else {
                            reasons.joinToString(" + ").replaceFirstChar { it.uppercase() } + " · local offline rank."
                        }
                    )
                )
            }

            for (cand in candidates.sortedByDescending { it.score }) {
                if (selected.size >= targetCount) break
                if (overlapsAny(cand.startSec, cand.endSec, selected)) continue
                selected.add(
                    HookCandidate(
                        rank = selected.size + 1,
                        title = makeTitle(cand.hookLine, "Highlight #${selected.size + 1}"),
                        hookLine = cand.hookLine,
                        startSec = cand.startSec,
                        endSec = cand.endSec,
                        viralScore = cand.score,
                        reason = cand.reason
                    )
                )
            }
        }

        // 3. Evenly spaced fallback if video has neither heatmap nor captions
        if (selected.size < targetCount) {
            val usableStart = minOf(8.0, totalDur * 0.05)
            val usableEnd = (totalDur - 15.0).coerceAtLeast(usableStart + 30.0)
            val step = ((usableEnd - usableStart) / (targetCount + 1)).coerceAtLeast(25.0)
            var cursor = usableStart
            var guard = 0
            while (selected.size < targetCount && cursor + 20.0 <= totalDur && guard < 20) {
                guard++
                val endSec = (cursor + 35.0).coerceAtMost(totalDur)
                if (!overlapsAny(cursor, endSec, selected)) {
                    selected.add(
                        HookCandidate(
                            rank = selected.size + 1,
                            title = "Segment @ ${formatSec(cursor)}",
                            hookLine = "Clip window ${formatSec(cursor)} → ${formatSec(endSec)}",
                            startSec = cursor,
                            endSec = endSec,
                            viralScore = 72,
                            reason = "Auto-spaced clip window (adjust with -1s/+1s before export)."
                        )
                    )
                }
                cursor += step
            }
        }

        return selected
            .sortedByDescending { it.viralScore }
            .take(targetCount)
            .mapIndexed { idx, item -> item.copy(rank = idx + 1) }
    }

    private fun snapWindow(
        rawStart: Double,
        targetDur: Double,
        totalDur: Double,
        segments: List<TranscriptSegment>
    ): Pair<Double, Double> {
        var startSec = rawStart.coerceIn(0.0, (totalDur - 15.0).coerceAtLeast(0.0))
        if (segments.isNotEmpty()) {
            val nearestStart = segments.minByOrNull { abs(it.startSec - startSec) }
            if (nearestStart != null && abs(nearestStart.startSec - startSec) <= 6.0) {
                startSec = nearestStart.startSec
            }
        }
        var endSec = (startSec + targetDur).coerceAtMost(totalDur)
        if (segments.isNotEmpty()) {
            val endCandidates = segments.filter { it.endSec in (startSec + 22.0)..(startSec + 46.0) }
            val bestEnd = endCandidates.minByOrNull { abs((it.endSec - startSec) - targetDur) }
            if (bestEnd != null) {
                endSec = bestEnd.endSec.coerceAtMost(totalDur)
            }
        }
        return startSec to endSec.coerceAtLeast(startSec + 10.0).coerceAtMost(totalDur)
    }

    private fun firstWordsInWindow(transcript: TranscriptResult, startSec: Double, endSec: Double): String {
        val segs = transcript.segments.filter { it.endSec > startSec && it.startSec < endSec }
        if (segs.isNotEmpty()) {
            return segs.take(2).joinToString(" ") { it.text }.trim().take(120)
        }
        val words = transcript.words.filter { it.startSec >= startSec && it.startSec <= endSec }
        return words.take(16).joinToString(" ") { it.word }.trim().take(120)
    }

    private fun makeTitle(hookLine: String, fallback: String): String {
        val clean = hookLine
            .replace(Regex("[^A-Za-z0-9\\s'?!$-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isBlank()) return fallback
        val words = clean.split(" ").take(6)
        val joined = words.joinToString(" ")
        return joined.replaceFirstChar { it.uppercase() }.take(38)
    }

    private fun overlapsAny(startSec: Double, endSec: Double, list: List<HookCandidate>): Boolean {
        return list.any { existing ->
            val overlapStart = maxOf(startSec, existing.startSec)
            val overlapEnd = minOf(endSec, existing.endSec)
            (overlapEnd - overlapStart) > 8.0
        }
    }
}
