package com.videohighlight.analyzer

import android.content.Context
import android.net.Uri
import com.videohighlight.model.VideoSegment

class VideoAnalyzer(context: Context) : AutoCloseable {

    private val scorer = HighlightScorer(context)

    suspend fun findHighlights(
        videoUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): List<VideoSegment> = scorer.scoreAndExtract(videoUri, onProgress)

    override fun close() = scorer.close()
}
