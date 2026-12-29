package com.capsule.recorder

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodecList
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingService : Service() {

    companion object {
        const val ACTION_START = "com.capsule.recorder.action.START"
        const val ACTION_STOP = "com.capsule.recorder.action.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_TARGET_WIDTH = "target_width"
        const val EXTRA_MIME = "mime"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_FPS = "fps"
        const val EXTRA_AUDIO = "audio"

        private const val CHANNEL_ID = "recording"
        private const val NOTIF_ID = 1001

        @Volatile var isRecording: Boolean = false
            private set
        @Volatile var startedAtMs: Long = 0L
            private set
        @Volatile var lastError: String? = null

        fun requestStop(context: Context) {
            val i = Intent(context, RecordingService::class.java).setAction(ACTION_STOP)
            context.startService(i)
        }

        fun elapsedMs(): Long =
            if (isRecording && startedAtMs > 0L) System.currentTimeMillis() - startedAtMs else 0L
    }

    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var engine: RecorderEngine? = null
    private var capsule: OverlayCapsule? = null
    private var capsuleShown = false
    private var stopping = false
    private var currentUri: Uri? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // The user or the system ended the projection (for example the status bar chip).
            if (isRecording) stopRecording()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val ms = elapsedMs()
            capsule?.setElapsed(ms)
            runCatching { notificationManager.notify(NOTIF_ID, buildNotification(ms)) }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows while the screen is being recorded"
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!isRecording) handleStart(intent)
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        val mime = intent.getStringExtra(EXTRA_MIME) ?: MIME_HEVC
        val audio = runCatching {
            AudioChoice.valueOf(intent.getStringExtra(EXTRA_AUDIO) ?: AudioChoice.BOTH.name)
        }.getOrDefault(AudioChoice.BOTH)

        val fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            (if (audio != AudioChoice.NONE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0)
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(0L), fgsTypes)

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = if (resultCode == Activity.RESULT_OK && resultData != null) {
            runCatching { mpm.getMediaProjection(resultCode, resultData) }.getOrNull()
        } else null
        if (mp == null) {
            lastError = "Screen capture permission was lost. Try again."
            finishService()
            return
        }
        mp.registerCallback(projectionCallback, handler)
        projection = mp

        val targetWidth = intent.getIntExtra(EXTRA_TARGET_WIDTH, 1080)
        val fps = intent.getIntExtra(EXTRA_FPS, RECORD_FPS).coerceIn(15, 60)
        val requestedBitrate = intent.getIntExtra(EXTRA_BITRATE, 4_000_000)

        val size = computeVideoSize(targetWidth, mime)
        val bitrate = clampBitrate(mime, requestedBitrate)

        // Save into the public Movies/Screen Recorder folder, so Gallery and Files see it.
        val name = "Rec_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val uri = Recordings.createPending(this, name)
        val pfd = if (uri != null) Recordings.openFd(this, uri) else null
        if (uri == null || pfd == null) {
            if (uri != null) Recordings.delete(this, uri)
            lastError = "Could not create the video file."
            finishService()
            return
        }
        currentUri = uri

        val eng = RecorderEngine(
            context = this,
            projection = mp,
            mime = mime,
            width = size.first,
            height = size.second,
            bitrate = bitrate,
            fps = fps,
            audioChoice = audio,
            outputFd = pfd,
            onError = { msg -> handler.post { handleEngineError(msg) } },
            onFinished = { ok -> handler.post { handleEngineFinished(ok) } }
        )
        engine = eng
        stopping = false
        isRecording = true
        startedAtMs = System.currentTimeMillis()
        lastError = null
        showCapsule()
        handler.post(ticker)
        eng.start()
    }

    private fun computeVideoSize(targetWidth: Int, mime: String): Pair<Int, Int> {
        val realW: Int
        val realH: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.maximumWindowMetrics.bounds
            realW = b.width()
            realH = b.height()
        } else {
            val dm = resources.displayMetrics
            realW = dm.widthPixels
            realH = dm.heightPixels
        }
        var alignW = 16
        var alignH = 16
        runCatching {
            val enc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) }
            }
            val caps = enc?.getCapabilitiesForType(mime)?.videoCapabilities
            if (caps != null) {
                alignW = caps.widthAlignment.coerceAtLeast(2)
                alignH = caps.heightAlignment.coerceAtLeast(2)
            }
        }
        val vw = (targetWidth / alignW) * alignW
        val rawH = Math.round(realH.toDouble() * vw / realW).toInt()
        val vh = (rawH / alignH) * alignH
        return vw to vh
    }

    private fun clampBitrate(mime: String, requested: Int): Int {
        var b = requested
        runCatching {
            val enc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) }
            }
            val caps = enc?.getCapabilitiesForType(mime)?.videoCapabilities
            if (caps != null) {
                val range = caps.bitrateRange
                b = requested.coerceIn(range.lower, range.upper)
            }
        }
        return b
    }

    private fun showCapsule() {
        if (capsuleShown) return
        if (!Settings.canDrawOverlays(this)) return
        runCatching {
            val c = OverlayCapsule(this) { handler.post { stopRecording() } }
            c.show()
            capsule = c
            capsuleShown = true
        }
    }

    private fun hideCapsule() {
        if (!capsuleShown) return
        runCatching { capsule?.hide() }
        capsule = null
        capsuleShown = false
    }

    private fun stopRecording() {
        if (stopping) return
        stopping = true
        isRecording = false
        handler.removeCallbacks(ticker)
        hideCapsule()
        val eng = engine
        if (eng != null) {
            eng.stop()
        } else {
            finishService()
        }
    }

    private fun handleEngineError(message: String) {
        lastError = message
        if (isRecording) stopRecording() else finishService()
    }

    private fun handleEngineFinished(ok: Boolean) {
        val uri = currentUri
        currentUri = null
        isRecording = false
        engine = null
        var saved = false
        if (ok && uri != null && Recordings.publish(this, uri)) {
            if (Recordings.sizeOf(this, uri) > 0L) {
                Recordings.register(this, uri)
                saved = true
            }
        }
        if (!saved) {
            if (uri != null) Recordings.delete(this, uri)
            if (lastError == null) lastError = "Recording could not be saved."
        }
        finishService()
    }

    private fun finishService() {
        handler.removeCallbacks(ticker)
        isRecording = false
        hideCapsule()
        val mp = projection
        projection = null
        if (mp != null) {
            runCatching { mp.unregisterCallback(projectionCallback) }
            runCatching { mp.stop() }
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun buildNotification(elapsed: Long): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle("Recording screen")
            .setContentText(formatDuration(elapsed))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (isRecording) {
            isRecording = false
            runCatching { engine?.stop() }
        }
        hideCapsule()
        super.onDestroy()
    }
}
