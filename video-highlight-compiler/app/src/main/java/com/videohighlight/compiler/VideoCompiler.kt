package com.videohighlight.compiler

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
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

        val sourcePath = resolveUri(sourceUri)
        val clipFiles = mutableListOf<File>()

        segments.forEachIndexed { idx, seg ->
            val outFile = File(clipsDir, "clip_$idx.mp4")
            val startSec = seg.startMs / 1000.0
            val durationSec = (seg.endMs - seg.startMs) / 1000.0

            val cmd = "-y -ss $startSec -i \"$sourcePath\" -t $durationSec -c copy \"${outFile.absolutePath}\""
            val success = runFfmpeg(cmd)
            if (success && outFile.exists() && outFile.length() > 0) {
                clipFiles += outFile
            }
            onProgress(0.1f + 0.7f * (idx + 1) / segments.size)
        }

        if (clipFiles.isEmpty()) {
            return@withContext HighlightResult(emptyList(), "", 0)
        }

        val concatList = File(cacheDir, "concat_list.txt")
        concatList.writeText(clipFiles.joinToString("\n") { "file '${it.absolutePath}'" })

        val outputsDir = File(
            context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES),
            "VideoHighlights"
        ).apply { mkdirs() }

        val outputFile = File(outputsDir, "highlight_${System.currentTimeMillis()}.mp4")
        val concatCmd = "-y -f concat -safe 0 -i \"${concatList.absolutePath}\" -c copy \"${outputFile.absolutePath}\""
        runFfmpeg(concatCmd)
        onProgress(1f)

        val totalMs = segments.sumOf { it.endMs - it.startMs }
        HighlightResult(segments, outputFile.absolutePath, totalMs)
    }

    private suspend fun runFfmpeg(cmd: String): Boolean =
        suspendCancellableCoroutine { cont ->
            FFmpegKit.executeAsync(cmd) { session ->
                cont.resume(ReturnCode.isSuccess(session.returnCode))
            }
        }

    private fun resolveUri(uri: Uri): String {
        if (uri.scheme == "file") return uri.path ?: ""
        val cursor = context.contentResolver.query(uri, arrayOf("_data"), null, null, null)
        return cursor?.use {
            if (it.moveToFirst()) it.getString(0) else uri.toString()
        } ?: uri.toString()
    }
}
