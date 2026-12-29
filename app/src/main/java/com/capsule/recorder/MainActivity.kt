package com.capsule.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.capsule.recorder.databinding.ActivityMainBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: RecorderPrefs
    private lateinit var adapter: RecordingsAdapter
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var selectedWidth = 1080
    private var selectedMime = MIME_HEVC
    private var selectedQuality = Quality.MEDIUM
    private var selectedAudio = AudioChoice.BOTH

    private val ticker = object : Runnable {
        override fun run() {
            if (RecordingService.isRecording) {
                binding.tvStatus.text = "Recording"
                binding.tvStatusSub.text =
                    "${selectedAudio.label} sound  ·  ${formatDuration(RecordingService.elapsedMs())}"
                main.postDelayed(this, 500)
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (needsAudio() && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Audio permission is needed for sound. Set Sound to None to record without it.", Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        continueStart()
    }

    private val overlayLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            launchConsent()
        } else {
            Toast.makeText(this, "The floating capsule needs the 'Display over other apps' permission.", Toast.LENGTH_LONG).show()
        }
    }

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            startRecordingService(result.resultCode, data)
        } else {
            Toast.makeText(this, "Screen capture permission was not granted.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = RecorderPrefs(this)
        selectedWidth = prefs.width
        selectedMime = prefs.mime
        selectedQuality = prefs.quality
        selectedAudio = prefs.audio

        adapter = RecordingsAdapter(
            onOpen = { item ->
                startActivity(
                    Intent(this, EditorActivity::class.java)
                        .putExtra(EditorActivity.EXTRA_URI, item.uri.toString())
                        .putExtra(EditorActivity.EXTRA_NAME, item.name)
                        .putExtra(EditorActivity.EXTRA_SIZE, item.sizeBytes)
                )
            },
            onDelete = { item -> confirmDelete(item) }
        )
        binding.rvRecordings.layoutManager = LinearLayoutManager(this)
        binding.rvRecordings.adapter = adapter
        binding.tvEmpty.visibility = View.GONE

        applySelectionToUi()
        setupListeners()
        updateSummary()
    }

    private fun applySelectionToUi() {
        binding.tgResolution.check(if (selectedWidth == 720) R.id.btnRes720 else R.id.btnRes1080)
        binding.tgCodec.check(if (selectedMime == MIME_AVC) R.id.btnAvc else R.id.btnHevc)
        binding.tgQuality.check(
            when (selectedQuality) {
                Quality.LOW -> R.id.btnQLow
                Quality.MEDIUM -> R.id.btnQMed
                Quality.HIGH -> R.id.btnQHigh
            }
        )
        binding.tgAudio.check(
            when (selectedAudio) {
                AudioChoice.BOTH -> R.id.btnAudioBoth
                AudioChoice.SYSTEM -> R.id.btnAudioSystem
                AudioChoice.MIC -> R.id.btnAudioMic
                AudioChoice.NONE -> R.id.btnAudioNone
            }
        )
    }

    private fun setupListeners() {
        binding.tgResolution.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedWidth = if (checkedId == R.id.btnRes720) 720 else 1080
            prefs.width = selectedWidth
            updateSummary()
        }
        binding.tgCodec.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMime = if (checkedId == R.id.btnAvc) MIME_AVC else MIME_HEVC
            prefs.mime = selectedMime
            updateSummary()
        }
        binding.tgQuality.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedQuality = when (checkedId) {
                R.id.btnQLow -> Quality.LOW
                R.id.btnQMed -> Quality.MEDIUM
                else -> Quality.HIGH
            }
            prefs.quality = selectedQuality
            updateSummary()
        }
        binding.tgAudio.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedAudio = when (checkedId) {
                R.id.btnAudioSystem -> AudioChoice.SYSTEM
                R.id.btnAudioMic -> AudioChoice.MIC
                R.id.btnAudioNone -> AudioChoice.NONE
                else -> AudioChoice.BOTH
            }
            prefs.audio = selectedAudio
            updateSummary()
        }
        binding.btnRecord.setOnClickListener {
            if (RecordingService.isRecording) {
                RecordingService.requestStop(this)
                main.postDelayed({ refreshState() }, 400)
            } else {
                onStartClicked()
            }
        }
    }

    private fun updateSummary() {
        val bitrate = bitrateFor(selectedQuality, selectedWidth)
        val mbPerMin = estimateMbPerMinute(bitrate, selectedAudio != AudioChoice.NONE)
        binding.tvEstimate.text = "About $mbPerMin MB per minute at ${selectedWidth}p with this setting."
        if (!RecordingService.isRecording) {
            val codecLabel = if (selectedMime == MIME_HEVC) "HEVC" else "H.264"
            binding.tvStatusSub.text =
                "${selectedWidth}p  ·  ${RECORD_FPS} fps  ·  $codecLabel  ·  ${selectedAudio.label} sound"
        }
    }

    private fun needsAudio(): Boolean = selectedAudio != AudioChoice.NONE

    private fun onStartClicked() {
        val needed = mutableListOf<String>()
        if (needsAudio() && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            continueStart()
        }
    }

    private fun continueStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow 'Display over other apps' so the floating capsule can show.", Toast.LENGTH_LONG).show()
            overlayLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        launchConsent()
    }

    private fun launchConsent() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        consentLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun startRecordingService(resultCode: Int, data: Intent) {
        val bitrate = bitrateFor(selectedQuality, selectedWidth)
        val intent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_RESULT_CODE, resultCode)
            putExtra(RecordingService.EXTRA_RESULT_DATA, data)
            putExtra(RecordingService.EXTRA_TARGET_WIDTH, selectedWidth)
            putExtra(RecordingService.EXTRA_MIME, selectedMime)
            putExtra(RecordingService.EXTRA_BITRATE, bitrate)
            putExtra(RecordingService.EXTRA_FPS, RECORD_FPS)
            putExtra(RecordingService.EXTRA_AUDIO, selectedAudio.name)
        }
        ContextCompat.startForegroundService(this, intent)
        main.postDelayed({ refreshState() }, 350)
    }

    private fun refreshState() {
        if (RecordingService.isRecording) {
            binding.btnRecord.text = "Stop recording"
            binding.tvStatus.text = "Recording"
            binding.tvStatusSub.text =
                "${selectedAudio.label} sound  ·  ${formatDuration(RecordingService.elapsedMs())}"
            main.removeCallbacks(ticker)
            main.post(ticker)
        } else {
            main.removeCallbacks(ticker)
            binding.btnRecord.text = "Start recording"
            binding.tvStatus.text = "Ready to record"
            updateSummary()
        }
    }

    private fun loadRecordings() {
        io.execute {
            val items = Recordings.load(this)
            main.post {
                if (isFinishing || isDestroyed) return@post
                adapter.submit(items)
                binding.tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun confirmDelete(item: RecordingItem) {
        AlertDialog.Builder(this)
            .setTitle("Delete recording?")
            .setMessage(item.name)
            .setPositiveButton("Delete") { _, _ ->
                Recordings.delete(this, item.uri)
                loadRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshState()
        loadRecordings()
        RecordingService.lastError?.let { err ->
            RecordingService.lastError = null
            Toast.makeText(this, err, Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        io.shutdown()
    }
}
