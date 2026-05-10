package com.videohighlight.compiler

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.videohighlight.model.HighlightResult
import com.videohighlight.model.VideoSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

class VideoCompiler(private val context: Context) {

    /**
     * Extracts each highlight segment from the source video via FFmpeg and
     * concatenates them into a single output file using the concat demuxer.
     * Re-encoding is avoided where possible by using stream copy (-c copy).
     */
    suspend fun compile(
        sourceUri: Uri,
        segments: List<VideoSegment>,
        onProgress: (Float) -> Unit = {}
    ): HighlightResult = withContext(Dispatchers.IO) {

        val cacheDir = context.cacheDir
        val clipsDir = File(cacheDir, "highlight_clips").apply { mkdirs() }
        clipsDir.listFiles()?.forEach { it.delete() }

        // Register the content URI with FFmpegKit so native code can read it
        // via /proc/self/fd/<fd> without bypassing scoped storage.
        val ffmpegSourcePath = FFmpegKitConfig.getSafParameterForRead(context, sourceUri)
            ?: return@withContext HighlightResult(emptyList(), "", 0)

        val clipFiles = mutableListOf<File>()

        segments.forEachIndexed { idx, seg ->
            val outFile = File(clipsDir, "clip_$idx.mp4")
            val startSec = seg.startMs / 1000.0
            val durationSec = (seg.endMs - seg.startMs) / 1000.0

            // Use argument-array form to avoid shell-injection via path characters
            val args = listOf(
                "-y",
                "-ss", startSec.toString(),
                "-i", ffmpegSourcePath,
                "-t", durationSec.toString(),
                "-c", "copy",
                outFile.absolutePath
            )
            val success = runFfmpeg(args)
            if (success && outFile.exists() && outFile.length() > 0) {
                clipFiles += outFile
            }
            onProgress(0.1f + 0.7f * (idx + 1) / segments.size)
        }

        if (clipFiles.isEmpty()) {
            return@withContext HighlightResult(emptyList(), "", 0)
        }

        // ffconcat format: plain absolute paths, no shell quoting
        val concatList = File(cacheDir, "concat_list.txt")
        // ffconcat requires paths with spaces to be quoted; always quoting is safe
        concatList.writeText(clipFiles.joinToString("\n") { "file '${it.absolutePath}'" })

        val outputsDir = (context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: context.filesDir)
            .let { File(it, "VideoHighlights") }
            .apply { mkdirs() }

        val outputFile = File(outputsDir, "highlight_${System.currentTimeMillis()}.mp4")
        val concatArgs = listOf(
            "-y",
            "-f", "concat",
            "-safe", "0",
            "-i", concatList.absolutePath,
            "-c", "copy",
            outputFile.absolutePath
        )
        val concatOk = runFfmpeg(concatArgs)
        onProgress(1f)

        if (!concatOk || !outputFile.exists() || outputFile.length() == 0L) {
            return@withContext HighlightResult(emptyList(), "", 0)
        }

        val totalMs = segments.sumOf { it.endMs - it.startMs }
        HighlightResult(segments, outputFile.absolutePath, totalMs)
    }

    private suspend fun runFfmpeg(args: List<String>): Boolean =
        suspendCancellableCoroutine { cont ->
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray()) { s ->
                if (cont.isActive) cont.resume(ReturnCode.isSuccess(s.returnCode))
            }
            cont.invokeOnCancellation { session.cancel() }
        }
}
