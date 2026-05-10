package com.videohighlight.analyzer

import android.content.Context
import android.net.Uri
import com.videohighlight.model.VideoSegment
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.sqrt

/**
 * Fuses audio, motion, and face signals into a single excitement score per window.
 * Segments scoring above a dynamic threshold are returned as highlight candidates.
 *
 * Weights are tuned empirically; audio spikes dominate because they are the most
 * reliable cross-genre excitement signal.
 */
class HighlightScorer(private val context: Context) : AutoCloseable {

    private val audioAnalyzer = AudioExcitementAnalyzer(context)
    private val motionAnalyzer = MotionAnalyzer(context)
    private val faceAnalyzer = FaceExpressionAnalyzer(context)

    companion object {
        private const val WEIGHT_AUDIO = 0.50f
        private const val WEIGHT_MOTION = 0.30f
        private const val WEIGHT_FACE = 0.20f
        private const val AUDIO_WINDOW_MS = 500L   // fine-grained audio spike detection
        private const val MOTION_WINDOW_MS = 1000L // I-frame seek interval (practical limit)
        private const val FACE_WINDOW_MS = 2000L   // ACCURATE mode is expensive; 2s is sufficient
        private const val MIN_SEGMENT_MS = 3_000L
        private const val PADDING_MS = 1_500L
    }

    suspend fun scoreAndExtract(
        videoUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): List<VideoSegment> = coroutineScope {

        onProgress(0.1f)
        val audioJob = async { audioAnalyzer.analyze(videoUri, AUDIO_WINDOW_MS) }
        val motionJob = async { motionAnalyzer.analyze(videoUri, MOTION_WINDOW_MS) }
        val faceJob = async { faceAnalyzer.analyze(videoUri, FACE_WINDOW_MS) }

        val audioWindows = audioJob.await().also { onProgress(0.4f) }
        val motionWindows = motionJob.await().also { onProgress(0.7f) }
        val faceWindows = faceJob.await().also { onProgress(0.85f) }

        // If there is no audio track, fall back to motion+face only with rescaled weights
        val hasAudio = audioWindows.isNotEmpty()
        val wAudio = if (hasAudio) WEIGHT_AUDIO else 0f
        val wMotion = if (hasAudio) WEIGHT_MOTION else 0.60f
        val wFace = if (hasAudio) WEIGHT_FACE else 0.40f

        val motionMap = motionWindows.associate { it.startMs to it.motionScore }
        val faceMap = faceWindows.associate { it.startMs to it.excitementScore }

        // Build a unified timeline from all available window start times
        val allTimes = (motionWindows.map { it.startMs } +
                faceWindows.map { it.startMs } +
                audioWindows.map { it.startMs }).toSortedSet()

        if (allTimes.isEmpty()) return@coroutineScope emptyList()

        // Normalize audio dB to [0,1]
        val dbValues = audioWindows.map { it.rmsDb }
        val dbMin = dbValues.minOrNull() ?: 0f
        val dbMax = (dbValues.maxOrNull() ?: 0f).coerceAtLeast(dbMin + 1f)

        val audioByTime = audioWindows.associate { it.startMs to it }

        val scored: List<Pair<Long, Float>> = allTimes.map { t ->
            val aw = audioByTime[t]
            val audioNorm = when {
                aw == null -> 0f
                aw.isSpike -> 1f
                else -> (aw.rmsDb - dbMin) / (dbMax - dbMin)
            }
            val motion = motionMap[t] ?: 0f
            val face = faceMap[t] ?: 0f
            t to (wAudio * audioNorm + wMotion * motion + wFace * face)
        }

        val scores = scored.map { it.second }
        if (scores.isEmpty()) return@coroutineScope emptyList()

        val mean = scores.average()
        val variance = scores.sumOf { (it - mean) * (it - mean) } / scores.size
        val std = sqrt(variance)
        // Guard against std=0 (uniform video) — use mean as threshold
        val threshold = if (std < 1e-6) mean else (mean + std)

        val hotWindows = scored.filter { it.second >= threshold }
        onProgress(1f)

        mergeIntoSegments(hotWindows, scored.toMap())
    }

    private fun mergeIntoSegments(
        hot: List<Pair<Long, Float>>,
        allScores: Map<Long, Float>
    ): List<VideoSegment> {
        if (hot.isEmpty()) return emptyList()

        val segments = mutableListOf<VideoSegment>()
        // Clamp segStart to 0 immediately to keep gap calculations correct
        var segStart = (hot.first().first - PADDING_MS).coerceAtLeast(0L)
        var segEnd = hot.first().first + WINDOW_MS + PADDING_MS
        var bestScore = hot.first().second

        for (i in 1 until hot.size) {
            val (t, score) = hot[i]
            if (t <= segEnd + WINDOW_MS) {
                segEnd = t + WINDOW_MS + PADDING_MS
                if (score > bestScore) bestScore = score
            } else {
                if (segEnd - segStart >= MIN_SEGMENT_MS) {
                    segments += buildSegment(segStart, segEnd, bestScore, allScores)
                }
                segStart = (t - PADDING_MS).coerceAtLeast(0L)
                segEnd = t + WINDOW_MS + PADDING_MS
                bestScore = score
            }
        }
        if (segEnd - segStart >= MIN_SEGMENT_MS) {
            segments += buildSegment(segStart, segEnd, bestScore, allScores)
        }

        return segments.sortedByDescending { it.score }
    }

    private fun buildSegment(
        start: Long,
        end: Long,
        score: Float,
        allScores: Map<Long, Float>
    ): VideoSegment {
        val reasons = mutableListOf<String>()
        val windowScores = allScores.entries
            .filter { it.key in start..end }
            .sortedByDescending { it.value }
        if (windowScores.isNotEmpty()) reasons += "peak at ${windowScores.first().key / 1000}s"
        if (score > 0.8f) reasons += "high excitement"
        return VideoSegment(start, end, score, reasons)
    }

    override fun close() = faceAnalyzer.close()
}
