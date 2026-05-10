package com.videohighlight.ui

import com.videohighlight.model.HighlightResult

sealed class ProgressState {
    object Idle : ProgressState()
    data class Analyzing(val progress: Float, val label: String) : ProgressState()
    data class Compiling(val progress: Float) : ProgressState()
    data class Done(val result: HighlightResult) : ProgressState()
    data class Error(val message: String) : ProgressState()
}
