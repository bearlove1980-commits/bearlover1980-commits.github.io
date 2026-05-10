package com.videohighlight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.videohighlight.databinding.ActivityMainBinding
import com.videohighlight.ui.MainViewModel
import com.videohighlight.ui.ProgressState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    private val pickVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { viewModel.process(it) }
    }

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) pickVideo.launch("video/*")
        else Snackbar.make(binding.root, "動画へのアクセス権限が必要です", Snackbar.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSelect.setOnClickListener { checkPermissionAndPick() }
        binding.btnReset.setOnClickListener { viewModel.reset() }

        lifecycleScope.launch {
            viewModel.state.collectLatest { state -> render(state) }
        }
    }

    private fun checkPermissionAndPick() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Manifest.permission.READ_MEDIA_VIDEO
        else
            Manifest.permission.READ_EXTERNAL_STORAGE

        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            pickVideo.launch("video/*")
        } else {
            requestPermission.launch(permission)
        }
    }

    private fun render(state: ProgressState) {
        when (state) {
            is ProgressState.Idle -> {
                binding.groupProgress.visibility = View.GONE
                binding.groupResult.visibility = View.GONE
                binding.btnSelect.isEnabled = true
                binding.btnReset.visibility = View.GONE
                binding.tvStatus.text = "動画を選んでハイライトを自動作成"
            }

            is ProgressState.Analyzing -> {
                binding.groupProgress.visibility = View.VISIBLE
                binding.groupResult.visibility = View.GONE
                binding.btnSelect.isEnabled = false
                binding.progressBar.progress = (state.progress * 100).toInt()
                binding.tvStatus.text = state.label
            }

            is ProgressState.Compiling -> {
                binding.groupProgress.visibility = View.VISIBLE
                binding.progressBar.progress = (state.progress * 100).toInt()
                binding.tvStatus.text = "動画を合成中…"
            }

            is ProgressState.Done -> {
                binding.groupProgress.visibility = View.GONE
                binding.groupResult.visibility = View.VISIBLE
                binding.btnSelect.isEnabled = true
                binding.btnReset.visibility = View.VISIBLE

                val totalSec = state.result.totalDurationMs / 1000
                binding.tvResult.text =
                    "完成！ハイライト ${state.result.segments.size} シーン (${totalSec}秒)\n" +
                    "保存先: ${state.result.outputPath}"

                binding.btnShare.setOnClickListener {
                    shareVideo(state.result.outputPath)
                }
            }

            is ProgressState.Error -> {
                binding.groupProgress.visibility = View.GONE
                binding.btnSelect.isEnabled = true
                binding.btnReset.visibility = View.VISIBLE
                Snackbar.make(binding.root, "エラー: ${state.message}", Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun shareVideo(path: String) {
        val uri = Uri.parse("file://$path")
        startActivity(Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }
}
