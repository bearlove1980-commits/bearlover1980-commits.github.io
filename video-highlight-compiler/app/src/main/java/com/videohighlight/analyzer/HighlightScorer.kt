package com.videohighlight.analyzer

import android.content.Context
import android.net.Uri
import com.videohighlight.model.VideoSegment
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Fuses audio, motion, and face signals into a single excitement score per window.
 * Segments scoring above a dynamic threshold are returned as highlight candidates.
 *
 * Weights are tuned empirically; audio spikes dominate because they are the most
 * reliable cross-genre excitement signal.
 */
class HighlightScorer(private val context: Context) {

    private val audioAnalyzer = AudioExcitementAnalyzer(context)
    private val motionAnalyzer = MotionAnalyzer(context)
    private val faceAnalyzer = FaceExpressionAnalyzer(context)

    companion object {
        private const val WEIGHT_AUDIO = 0.50f
        private const val WEIGHT_MOTION = 0.30f
        private const val WEIGHT_FACE = 0.20f
        private const val WINDOW_MS = 500L
        private const val MIN_SEGMENT_MS = 3_000L
        private const val PADDING_MS = 1_500L
    }

    suspend fun scoreAndExtract(
        videoUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): List<VideoSegment> = coroutineScope {

        onProgress(0.1f)
        val audioJob = async { audioAnalyzer.analyze(videoUri, WINDOW_MS) }
        val motionJob = async { motionAnalyzer.analyze(videoUri, WINDOW_MS) }
        val faceJob = async { faceAnalyzer.analyze(videoUri, WINDOW_MS) }

        val audioWindows = audioJob.await().also { onProgress(0.4f) }
        val motionWindows = motionJob.await().also { onProgress(0.7f) }
        val faceWindows = faceJob.await().also { onProgress(0.85f) }

        val motionMap = motionWindows.associate { it.startMs to it.motionScore }
        val faceMap = faceWindows.associate { it.startMs to it.excitementScore }

        // Normalize audio dB to [0,1]
        val dbValues = audioWindows.map { it.rmsDb }
        val dbMin = dbValues.minOrNull() ?: 0f
        val dbMax = dbValues.maxOrNull()?.coerceAtLeast(dbMin + 1f) ?: 1f

        val scored = audioWindows.map { aw ->
            val audioNorm = if (aw.isSpike) 1f else (aw.rmsDb - dbMin) / (dbMax - dbMin)
            val motion = motionMap[aw.startMs] ?: 0f
            val face = faceMap[aw.startMs] ?: 0f
            val combined = WEIGHT_AUDIO * audioNorm + WEIGHT_MOTION * motion + WEIGHT_FACE * face
            aw.startMs to combined
        }

        val scores = scored.map { it.second }
        val mean = scores.average()
        val std = kotlin.math.sqrt(scores.sumOf { (it - mean) * (it - mean) } / scores.size)
        val threshold = (mean + std).toFloat()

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
        var segStart = hot.first().first - PADDING_MS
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
                segStart = t - PADDING_MS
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
        return VideoSegment(start.coerceAtLeast(0), end, score, reasons)
    }
}
