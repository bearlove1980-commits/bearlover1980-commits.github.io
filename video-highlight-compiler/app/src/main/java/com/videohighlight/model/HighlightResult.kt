package com.videohighlight.model

data class HighlightResult(
    val segments: List<VideoSegment>,
    val outputPath: String,
    val totalDurationMs: Long
)
