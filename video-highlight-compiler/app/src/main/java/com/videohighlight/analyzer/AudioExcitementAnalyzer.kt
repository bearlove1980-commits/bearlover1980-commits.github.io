package com.videohighlight.analyzer

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Extracts per-window RMS energy and detects sudden volume spikes
 * that correlate with crowd reactions, applause, etc.
 */
class AudioExcitementAnalyzer(private val context: Context) {

    data class AudioWindow(val startMs: Long, val rmsDb: Float, val isSpike: Boolean)

    suspend fun analyze(videoUri: Uri, windowMs: Long = 500L): List<AudioWindow> =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(context, videoUri, null)

                val audioTrack = (0 until extractor.trackCount).firstOrNull { i ->
                    extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                } ?: return@withContext emptyList()

                extractor.selectTrack(audioTrack)
                val format = extractor.getTrackFormat(audioTrack)
                val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                codec.configure(format, null, null, 0)
                codec.start()

                val samplesPerWindow = (sampleRate * windowMs / 1000).toInt()
                val pcmBuffer = ShortArray(samplesPerWindow * channelCount)
                var pcmOffset = 0
                val windows = mutableListOf<AudioWindow>()
                var windowStart = 0L
                var inputDone = false

                val bufferInfo = MediaCodec.BufferInfo()

                while (true) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            val shorts = outBuf.asShortBuffer()
                            val available = shorts.remaining()
                            var i = 0
                            while (i < available) {
                                val toCopy = minOf(available - i, samplesPerWindow * channelCount - pcmOffset)
                                val tmp = ShortArray(toCopy)
                                shorts.get(tmp)
                                tmp.copyInto(pcmBuffer, pcmOffset)
                                pcmOffset += toCopy
                                i += toCopy

                                if (pcmOffset >= samplesPerWindow * channelCount) {
                                    val rms = computeRms(pcmBuffer, channelCount)
                                    windows += AudioWindow(windowStart, rms, false)
                                    windowStart += windowMs
                                    pcmOffset = 0
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)

                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { /* ignore */ }
                        // INFO_TRY_AGAIN_LATER: only break if input is also done
                        else -> { if (inputDone) break }
                    }
                }

                markSpikes(windows)
            } finally {
                codec?.stop()
                codec?.release()
                extractor.release()
            }
        }

    private fun computeRms(samples: ShortArray, channels: Int): Float {
        var sumSq = 0.0
        val monoCount = samples.size / channels
        for (i in 0 until monoCount) {
            var sum = 0.0
            for (c in 0 until channels) sum += samples[i * channels + c]
            val mono = sum / channels
            sumSq += mono * mono
        }
        // Use 0.5 as floor to preserve quiet-window relative ordering
        val rms = sqrt(sumSq / monoCount).coerceAtLeast(0.5)
        return (20.0 * log10(rms / 32768.0)).toFloat()
    }

    /**
     * A window is a spike if its RMS exceeds the rolling mean by more than
     * 1.5 standard deviations — catches sudden cheering without hard thresholds.
     */
    private fun markSpikes(windows: List<AudioWindow>): List<AudioWindow> {
        if (windows.size < 2) return windows
        val values = windows.map { it.rmsDb.toDouble() }
        val mean = values.average()
        val std = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
        val threshold = mean + 1.5 * std
        return windows.map { w -> w.copy(isSpike = w.rmsDb >= threshold) }
    }
}
