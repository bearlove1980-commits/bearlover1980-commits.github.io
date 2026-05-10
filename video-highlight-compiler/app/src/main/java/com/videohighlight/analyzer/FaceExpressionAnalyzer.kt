package com.videohighlight.analyzer

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Uses ML Kit Face Detection to score frames by the number of smiling/surprised
 * faces detected — a proxy for crowd/participant excitement.
 */
class FaceExpressionAnalyzer(private val context: Context) : AutoCloseable {

    data class FaceWindow(val startMs: Long, val excitementScore: Float)

    // Initialised lazily so construction does not block the main thread
    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
    }

    suspend fun analyze(videoUri: Uri, sampleIntervalMs: Long = 1000L): List<FaceWindow> =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, videoUri)

                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: return@withContext emptyList()

                val windows = mutableListOf<FaceWindow>()
                var t = 0L

                while (t < durationMs) {
                    val bitmap = retriever.getFrameAtTime(
                        t * 1000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                    if (bitmap != null) {
                        val score = detectFaceExcitement(bitmap)
                        bitmap.recycle()
                        windows += FaceWindow(t, score)
                    }
                    t += sampleIntervalMs
                }

                windows
            } finally {
                retriever.release()
            }
        }

    private suspend fun detectFaceExcitement(bitmap: android.graphics.Bitmap): Float =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            detector.process(image)
                .addOnSuccessListener { faces ->
                    if (!cont.isActive) return@addOnSuccessListener
                    if (faces.isEmpty()) {
                        cont.resume(0f)
                        return@addOnSuccessListener
                    }
                    var score = 0f
                    for (face in faces) {
                        score += face.smilingProbability ?: 0f
                        score += ((face.leftEyeOpenProbability ?: 0f) +
                                (face.rightEyeOpenProbability ?: 0f)) * 0.25f
                    }
                    cont.resume((score / faces.size).coerceIn(0f, 1f))
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(0f)
                }
        }

    override fun close() = detector.close()
}
