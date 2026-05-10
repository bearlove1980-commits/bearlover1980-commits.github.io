package com.videohighlight.analyzer

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Samples frames at regular intervals and computes inter-frame pixel difference
 * as a proxy for on-screen motion intensity.
 */
class MotionAnalyzer(private val context: Context) {

    data class MotionWindow(val startMs: Long, val motionScore: Float)

    suspend fun analyze(videoUri: Uri, sampleIntervalMs: Long = 500L): List<MotionWindow> =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, videoUri)

            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: return@withContext emptyList()

            val windows = mutableListOf<MotionWindow>()
            var prevFrame: Bitmap? = null

            var t = 0L
            while (t < durationMs) {
                val frame = retriever.getFrameAtTime(
                    t * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )?.let { scaledDown(it) }

                if (frame != null && prevFrame != null) {
                    windows += MotionWindow(t, frameDiff(prevFrame!!, frame))
                }
                prevFrame = frame
                t += sampleIntervalMs
            }

            retriever.release()
            normalise(windows)
        }

    private fun scaledDown(src: Bitmap): Bitmap =
        Bitmap.createScaledBitmap(src, 160, 90, false)

    private fun frameDiff(a: Bitmap, b: Bitmap): Float {
        var diff = 0L
        val w = a.width; val h = a.height
        for (x in 0 until w) for (y in 0 until h) {
            val pa = a.getPixel(x, y)
            val pb = b.getPixel(x, y)
            diff += abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF)).toLong()
            diff += abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF)).toLong()
            diff += abs((pa and 0xFF) - (pb and 0xFF)).toLong()
        }
        return diff.toFloat() / (w * h * 3 * 255f)
    }

    private fun normalise(windows: List<MotionWindow>): List<MotionWindow> {
        if (windows.isEmpty()) return windows
        val max = windows.maxOf { it.motionScore }.coerceAtLeast(1e-6f)
        return windows.map { it.copy(motionScore = it.motionScore / max) }
    }
}
