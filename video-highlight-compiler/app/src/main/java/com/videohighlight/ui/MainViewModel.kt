package com.videohighlight.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.videohighlight.R
import com.videohighlight.analyzer.VideoAnalyzer
import com.videohighlight.compiler.VideoCompiler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainViewModel(private val app: Application) : AndroidViewModel(app) {

    private val analyzer = VideoAnalyzer(app)
    private val compiler = VideoCompiler(app)

    private val _state = MutableStateFlow<ProgressState>(ProgressState.Idle)
    val state: StateFlow<ProgressState> = _state

    fun process(videoUri: Uri) {
        viewModelScope.launch {
            try {
                _state.value = ProgressState.Analyzing(0f, app.getString(R.string.status_analyzing_audio))

                val segments = analyzer.findHighlights(videoUri) { p ->
                    val label = when {
                        p < 0.4f -> app.getString(R.string.status_analyzing_audio)
                        p < 0.7f -> app.getString(R.string.status_analyzing_motion)
                        p < 0.85f -> app.getString(R.string.status_analyzing_face)
                        else -> app.getString(R.string.status_scoring)
                    }
                    _state.value = ProgressState.Analyzing(p, label)
                }

                if (segments.isEmpty()) {
                    _state.value = ProgressState.Error(app.getString(R.string.error_no_highlights))
                    return@launch
                }

                _state.value = ProgressState.Compiling(0f)

                val result = compiler.compile(videoUri, segments) { p ->
                    _state.value = ProgressState.Compiling(p)
                }

                if (result.outputPath.isEmpty()) {
                    _state.value = ProgressState.Error(app.getString(R.string.error_no_highlights))
                    return@launch
                }

                _state.value = ProgressState.Done(result)
            } catch (e: Exception) {
                _state.value = ProgressState.Error(e.message ?: "Unknown error")
            }
        }
    }

    fun reset() {
        _state.value = ProgressState.Idle
    }

    override fun onCleared() {
        super.onCleared()
        // Cancel any in-flight FFmpeg sessions
        com.arthenica.ffmpegkit.FFmpegKit.cancel()
        analyzer.close()
    }
}
