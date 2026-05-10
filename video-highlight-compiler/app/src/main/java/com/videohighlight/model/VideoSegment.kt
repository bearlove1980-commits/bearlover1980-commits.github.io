package com.videohighlight.model

data class VideoSegment(
    val startMs: Long,
    val endMs: Long,
    val score: Float,
    val reasons: List<String>
)
