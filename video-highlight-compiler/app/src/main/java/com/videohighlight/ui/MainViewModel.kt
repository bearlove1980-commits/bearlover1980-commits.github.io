package com.videohighlight.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.videohighlight.analyzer.VideoAnalyzer
import com.videohighlight.compiler.VideoCompiler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val analyzer = VideoAnalyzer(app)
    private val compiler = VideoCompiler(app)

    private val _state = MutableStateFlow<ProgressState>(ProgressState.Idle)
    val state: StateFlow<ProgressState> = _state

    fun process(videoUri: Uri) {
        viewModelScope.launch {
            try {
                _state.value = ProgressState.Analyzing(0f, "動画を解析中…")

                val segments = analyzer.findHighlights(videoUri) { p ->
                    val label = when {
                        p < 0.4f -> "音声を解析中…"
                        p < 0.7f -> "動きを解析中…"
                        p < 0.85f -> "表情を解析中…"
                        else -> "スコアリング中…"
                    }
                    _state.value = ProgressState.Analyzing(p, label)
                }

                if (segments.isEmpty()) {
                    _state.value = ProgressState.Error("ハイライト区間が見つかりませんでした")
                    return@launch
                }

                _state.value = ProgressState.Compiling(0f)

                val result = compiler.compile(videoUri, segments) { p ->
                    _state.value = ProgressState.Compiling(p)
                }

                _state.value = ProgressState.Done(result)
            } catch (e: Exception) {
                _state.value = ProgressState.Error(e.message ?: "不明なエラー")
            }
        }
    }

    fun reset() {
        _state.value = ProgressState.Idle
    }
}
