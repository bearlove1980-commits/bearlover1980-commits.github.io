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
            try {
                retriever.setDataSource(context, videoUri)

                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: return@withContext emptyList()

                val windows = mutableListOf<MotionWindow>()
                var prevPixels: IntArray? = null

                var t = 0L
                while (t < durationMs) {
                    // OPTION_CLOSEST_SYNC is fast (I-frame only). Motion detection
                    // only needs relative change between samples, so keyframe aliasing
                    // is acceptable and far faster than OPTION_CLOSEST on long videos.
                    val raw = retriever.getFrameAtTime(
                        t * 1000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                    if (raw != null) {
                        val scaled = scaledDown(raw)
                        raw.recycle()                    // release full-res allocation
                        val pixels = extractPixels(scaled)
                        scaled.recycle()

                        if (prevPixels != null) {
                            windows += MotionWindow(t, pixelDiff(prevPixels!!, pixels))
                        }
                        prevPixels = pixels
                    }
                    t += sampleIntervalMs
                }

                normalise(windows)
            } finally {
                retriever.release()
            }
        }

    private fun scaledDown(src: Bitmap): Bitmap =
        Bitmap.createScaledBitmap(src, 160, 90, false)

    /** Extract pixels into a flat IntArray via a single JNI call — avoids per-pixel getPixel(). */
    private fun extractPixels(bmp: Bitmap): IntArray {
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return pixels
    }

    private fun pixelDiff(a: IntArray, b: IntArray): Float {
        var diff = 0L
        for (i in a.indices) {
            val pa = a[i]; val pb = b[i]
            diff += abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF)).toLong()
            diff += abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF)).toLong()
            diff += abs((pa and 0xFF) - (pb and 0xFF)).toLong()
        }
        return diff.toFloat() / (a.size * 3 * 255f)
    }

    private fun normalise(windows: List<MotionWindow>): List<MotionWindow> {
        if (windows.isEmpty()) return windows
        val max = windows.maxOf { it.motionScore }.coerceAtLeast(1e-6f)
        return windows.map { it.copy(motionScore = it.motionScore / max) }
    }
}
