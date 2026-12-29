package com.capsule.recorder

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.capsule.recorder.databinding.ActivityEditorBinding
import com.google.android.material.slider.RangeSlider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@UnstableApi
class EditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_NAME = "name"
        const val EXTRA_SIZE = "size"
        private const val SLIDER_MAX = 200f
    }

    private lateinit var binding: ActivityEditorBinding
    private lateinit var inputUri: Uri
    private lateinit var inputName: String
    private var player: ExoPlayer? = null
    private var transformer: Transformer? = null
    private var outputFile: File? = null
    private var durationMs: Long = 0L
    private var initialized = false
    private var exporting = false
    private var videoW = 0
    private var videoH = 0
    private var updatingCrop = false
    private val handler = Handler(Looper.getMainLooper())
    private val progressHolder = ProgressHolder()
    private var seeking = false
    private var resumeAfterSeek = false
    private var durationUiMs: Long = 0L

    private val playTicker = object : Runnable {
        override fun run() {
            updatePlaybackUi()
            handler.postDelayed(this, 200)
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val t = transformer
            if (t != null) {
                val state = t.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    binding.progressExport.progress = progressHolder.progress
                    binding.tvProgress.text = "${progressHolder.progress}%"
                }
            }
            if (exporting) handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uriString = intent.getStringExtra(EXTRA_URI)
        val parsed = uriString?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (parsed == null) {
            Toast.makeText(this, "Recording not found.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        inputUri = parsed
        inputName = intent.getStringExtra(EXTRA_NAME) ?: "Recording.mp4"
        val inputSize = intent.getLongExtra(EXTRA_SIZE, 0L)

        binding = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tvInfo.text = "$inputName  ·  ${formatSize(inputSize)}"
        binding.toolbar.setNavigationOnClickListener { closeOrKeepExporting() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                closeOrKeepExporting()
            }
        })

        setupPlayer()
        setupControls()
        setupPlaybackControls()
    }

    private fun closeOrKeepExporting() {
        if (exporting) {
            Toast.makeText(this, "Wait for the export to finish.", Toast.LENGTH_SHORT).show()
        } else {
            finish()
        }
    }

    private fun setupPlayer() {
        val p = ExoPlayer.Builder(this).build()
        player = p
        binding.playerView.player = p
        p.repeatMode = Player.REPEAT_MODE_ONE
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val d = p.duration
                    if (d != C.TIME_UNSET && d > 0) {
                        durationUiMs = d
                        if (!initialized) initTimeline(d)
                        updatePlaybackUi()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoW = videoSize.width
                videoH = videoSize.height
                binding.cropOverlay.setVideoSize(videoW, videoH)
            }
        })
        p.setMediaItem(MediaItem.fromUri(inputUri))
        p.prepare()
        p.playWhenReady = true
        binding.playerView.setOnClickListener {
            if (p.isPlaying) p.pause() else p.play()
        }
    }

    private fun setupPlaybackControls() {
        binding.btnPlayPause.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
            updatePlayPauseIcon()
        }
        binding.seekPlayback.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.tvPlayTime.text =
                        "${formatDuration(seekToMs(progress))} / ${formatDuration(durationUiMs)}"
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                val p = player ?: return
                seeking = true
                resumeAfterSeek = p.playWhenReady
                p.pause()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                val p = player ?: return
                seeking = false
                p.seekTo(seekToMs(seekBar.progress))
                if (resumeAfterSeek) p.play()
                updatePlayPauseIcon()
            }
        })
        handler.post(playTicker)
    }

    private fun seekToMs(progress: Int): Long = (progress / 1000f * durationUiMs).toLong()

    private fun updatePlaybackUi() {
        val p = player ?: return
        if (durationUiMs <= 0L) {
            binding.tvPlayTime.text =
                "${formatDuration(0L)} / ${formatDuration(0L)}"
            return
        }
        if (!seeking) {
            val pos = p.currentPosition.coerceIn(0L, durationUiMs)
            binding.seekPlayback.progress = ((pos * 1000L) / durationUiMs).toInt().coerceIn(0, 1000)
            binding.tvPlayTime.text =
                "${formatDuration(pos)} / ${formatDuration(durationUiMs)}"
        }
        updatePlayPauseIcon()
    }

    private fun updatePlayPauseIcon() {
        val playing = player?.isPlaying == true
        binding.btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun initTimeline(duration: Long) {
        durationMs = duration
        initialized = true
        binding.sliderTrim.isEnabled = true
        binding.sliderTrim.valueFrom = 0f
        binding.sliderTrim.valueTo = SLIDER_MAX
        binding.sliderTrim.stepSize = 1f
        binding.sliderTrim.values = listOf(0f, SLIDER_MAX)
        updateTrimLabels(0f, SLIDER_MAX)
    }

    private fun setupControls() {
        binding.tvTrimStart.text = "Start 00:00"
        binding.tvTrimLen.text = "Length 00:00"
        binding.tvTrimEnd.text = "End 00:00"

        binding.sliderTrim.addOnChangeListener { slider, _, _ ->
            val values = slider.values
            updateTrimLabels(values[0], values[1])
        }
        binding.sliderTrim.addOnSliderTouchListener(object : RangeSlider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: RangeSlider) = Unit
            override fun onStopTrackingTouch(slider: RangeSlider) {
                previewTrimmed()
            }
        })

        binding.tgCrop.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || updatingCrop) return@addOnButtonCheckedListener
            if (binding.btnManualCrop.isChecked) {
                updatingCrop = true
                binding.btnManualCrop.isChecked = false
                updatingCrop = false
            }
            val aspect = when (checkedId) {
                R.id.btnCrop169 -> 16f / 9f
                R.id.btnCrop916 -> 9f / 16f
                R.id.btnCrop11 -> 1f
                R.id.btnCrop43 -> 4f / 3f
                else -> null
            }
            binding.cropOverlay.setPreset(aspect)
        }
        updatingCrop = true
        binding.tgCrop.check(R.id.btnCropNone)
        updatingCrop = false

        binding.btnManualCrop.addOnCheckedChangeListener { _, isChecked ->
            if (updatingCrop) return@addOnCheckedChangeListener
            if (isChecked) {
                updatingCrop = true
                binding.tgCrop.clearChecked()
                updatingCrop = false
                binding.cropOverlay.enableManual()
                Toast.makeText(this, "Drag the box or its corners to set the crop.", Toast.LENGTH_SHORT).show()
            } else if (binding.tgCrop.checkedButtonId == -1) {
                binding.tgCrop.check(R.id.btnCropNone)
            }
        }

        binding.cropOverlay.onRectChanged = { updateCropLabel() }
        updateCropLabel()

        binding.btnExport.setOnClickListener { startExport() }
    }

    private fun updateCropLabel() {
        if (videoW <= 0 || videoH <= 0) return
        val r = binding.cropOverlay.cropRect
        val cw = Math.round(videoW * (r.right - r.left))
        val ch = Math.round(videoH * (r.bottom - r.top))
        binding.tvInfo.text = "$inputName  ·  crop $cw × $ch"
    }

    private fun updateTrimLabels(startV: Float, endV: Float) {
        val s = sliderToMs(startV)
        val e = sliderToMs(endV)
        binding.tvTrimStart.text = "Start ${formatDuration(s)}"
        binding.tvTrimLen.text = "Length ${formatDuration(e - s)}"
        binding.tvTrimEnd.text = "End ${formatDuration(e)}"
    }

    private fun sliderToMs(v: Float): Long = (v / SLIDER_MAX * durationMs).toLong()

    private fun trimStartMs(): Long = sliderToMs(binding.sliderTrim.values[0])

    private fun trimEndMs(): Long = sliderToMs(binding.sliderTrim.values[1])

    private fun previewTrimmed() {
        val p = player ?: return
        if (exporting || !initialized) return
        val start = trimStartMs()
        val end = trimEndMs()
        if (end - start < 300) return
        val item = MediaItem.Builder()
            .setUri(inputUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(start)
                    .setEndPositionMs(end)
                    .build()
            )
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    private fun startExport() {
        if (exporting || !initialized) return
        val startMs = trimStartMs().coerceIn(0L, durationMs)
        val endMs = trimEndMs().coerceIn(0L, durationMs)
        if (endMs - startMs < 500) {
            Toast.makeText(this, "Keep at least 0.5 seconds.", Toast.LENGTH_SHORT).show()
            return
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outName = inputName.substringBeforeLast('.') + "_edit_" + stamp + ".mp4"
        val out = File(cacheDir, "export_" + stamp + ".mp4")
        outputFile = out

        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(inputUri)
            .setClippingConfiguration(clipping)
            .build()

        // Crop: the overlay stores the kept area in 0..1. Convert it to Media3 crop
        // coordinates (normalized device coordinates, -1..1).
        val effects = mutableListOf<Effect>()
        val r = binding.cropOverlay.cropRect
        val full = r.left <= 0.001f && r.top <= 0.001f && r.right >= 0.999f && r.bottom >= 0.999f
        if (!full && videoW > 0 && videoH > 0) {
            val leftN = (2f * r.left - 1f).coerceIn(-1f, 1f)
            val rightN = (2f * r.right - 1f).coerceIn(-1f, 1f)
            val bottomN = (2f * r.bottom - 1f).coerceIn(-1f, 1f)
            val topN = (2f * r.top - 1f).coerceIn(-1f, 1f)
            if (rightN - leftN > 0.01f && topN - bottomN > 0.01f) {
                effects.add(Crop(leftN, rightN, bottomN, topN))
                val outW = even(Math.round(videoW * (r.right - r.left)).toInt())
                val outH = even(Math.round(videoH * (r.bottom - r.top)).toInt())
                effects.add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT))
            }
        }

        val editedBuilder = EditedMediaItem.Builder(mediaItem)
        if (effects.isNotEmpty()) {
            editedBuilder.setEffects(Effects(emptyList<AudioProcessor>(), effects))
        }
        val edited = editedBuilder.build()

        exporting = true
        setUiBusy(true)
        player?.pause()
        binding.progressExport.progress = 0
        binding.tvProgress.text = "0%"

        val t = Transformer.Builder(this)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    onExportFinished(out, outName, null)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    onExportFinished(out, outName, exportException)
                }
            })
            .build()
        transformer = t
        t.start(edited, out.absolutePath)
        handler.post(progressTicker)
    }

    private fun even(v: Int): Int {
        val min = 16
        val e = v - (v % 2)
        return if (e < min) min else e
    }

    private fun setUiBusy(busy: Boolean) {
        binding.btnExport.isEnabled = !busy
        binding.sliderTrim.isEnabled = !busy && initialized
        binding.cbDeleteSource.isEnabled = !busy
        binding.btnManualCrop.isEnabled = !busy
        binding.tgCrop.isEnabled = !busy
        for (i in 0 until binding.tgCrop.childCount) binding.tgCrop.getChildAt(i).isEnabled = !busy
        binding.btnExport.text = if (busy) "Saving…" else "Save copy"
        binding.progressExport.visibility = if (busy) View.VISIBLE else View.GONE
        binding.tvProgress.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun onExportFinished(out: File, outName: String, error: Exception?) {
        handler.removeCallbacks(progressTicker)
        exporting = false
        transformer = null
        outputFile = null
        if (error != null || !out.exists() || out.length() == 0L) {
            runCatching { out.delete() }
            setUiBusy(false)
            val msg = error?.message ?: "unknown error"
            Toast.makeText(this, "Export failed: $msg", Toast.LENGTH_LONG).show()
            return
        }
        val newSize = out.length()
        val saved = Recordings.importFile(this, out, outName)
        runCatching { out.delete() }
        if (saved == null) {
            setUiBusy(false)
            Toast.makeText(this, "Could not save the edited video.", Toast.LENGTH_LONG).show()
            return
        }
        if (binding.cbDeleteSource.isChecked) {
            Recordings.delete(this, inputUri)
        }
        Toast.makeText(this, "Saved $outName (${formatSize(newSize)})", Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(playTicker)
        handler.removeCallbacksAndMessages(null)
        if (exporting) {
            runCatching { transformer?.cancel() }
        }
        outputFile?.let { runCatching { it.delete() } }
        runCatching { player?.release() }
        player = null
    }
}
