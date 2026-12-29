package com.capsule.recorder

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures the screen into a hardware video encoder and (optionally) mixes system
 * playback audio and microphone audio into one AAC track. Both tracks go to one MP4 file.
 */
class RecorderEngine(
    private val context: Context,
    private val projection: MediaProjection,
    private val mime: String,
    private val width: Int,
    private val height: Int,
    private val bitrate: Int,
    private val fps: Int,
    private val audioChoice: AudioChoice,
    private val outputFd: ParcelFileDescriptor,
    private val onError: (String) -> Unit,
    private val onFinished: (Boolean) -> Unit
) {
    private val hasAudio = audioChoice != AudioChoice.NONE
    private val muxer = MuxerController(outputFd, hasAudio)
    private val errorReported = AtomicBoolean(false)
    private val videoReady = CountDownLatch(1)

    @Volatile private var running = true
    @Volatile private var eosSignalled = false
    @Volatile private var videoCodec: MediaCodec? = null
    @Volatile private var audioRecordSystem: AudioRecord? = null
    @Volatile private var audioRecordMic: AudioRecord? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    fun start() {
        videoThread = Thread({ runVideo() }, "capsule-video").also { it.start() }
        if (hasAudio) audioThread = Thread({ runAudio() }, "capsule-audio").also { it.start() }
    }

    fun stop() {
        running = false
        val vc = videoCodec
        if (vc != null && !eosSignalled) {
            runCatching { vc.signalEndOfInputStream() }.onSuccess { eosSignalled = true }
        }
        runCatching { audioRecordSystem?.stop() }
        runCatching { audioRecordMic?.stop() }
        Thread({
            runCatching { videoThread?.join(5000) }
            runCatching { audioThread?.join(5000) }
            onFinished(muxer.finish())
        }, "capsule-stop").start()
    }

    private fun reportError(message: String) {
        if (errorReported.compareAndSet(false, true)) onError(message)
    }

    // ---------------------------------------------------------------- video

    private fun runVideo() {
        var codec: MediaCodec? = null
        var surface: Surface? = null
        var vd: VirtualDisplay? = null
        try {
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType(mime)
            videoCodec = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            vd = projection.createVirtualDisplay(
                "capsule-recorder",
                width,
                height,
                context.resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null
            )
            val info = MediaCodec.BufferInfo()
            videoReady.countDown()
            var basePtsUs = -1L
            var idleAfterStop = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, 10_000)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxer.setVideoFormat(codec.outputFormat)
                } else if (idx >= 0) {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        // Surface frames carry the system uptime as their timestamp. Shift the
                        // video track to start at 0, so it matches the audio track (also 0-based).
                        if (basePtsUs < 0L) basePtsUs = info.presentationTimeUs
                        info.presentationTimeUs = (info.presentationTimeUs - basePtsUs).coerceAtLeast(0L)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeVideo(buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!running) {
                        if (!eosSignalled) {
                            runCatching { codec.signalEndOfInputStream() }.onSuccess { eosSignalled = true }
                        }
                        idleAfterStop++
                        if (idleAfterStop > 200) break
                    }
                }
            }
        } catch (t: Throwable) {
            val label = if (mime == MIME_HEVC) "HEVC" else "H.264"
            reportError("Could not record video with $label. ${t.message ?: t.javaClass.simpleName}. Try H.264 if the problem stays.")
        } finally {
            videoReady.countDown()
            runCatching { vd?.release() }
            runCatching { surface?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            videoCodec = null
        }
    }

    // ---------------------------------------------------------------- audio

    private fun createSystemRecord(sampleRate: Int): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 8192)
        val record = AudioRecord.Builder()
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            throw IllegalStateException("System audio source is not available")
        }
        return record
    }

    private fun createMicRecord(sampleRate: Int): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 8192)
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            throw IllegalStateException("Microphone is not available")
        }
        return record
    }

    private fun runAudio() {
        var codec: MediaCodec? = null
        var sysRec: AudioRecord? = null
        var micRec: AudioRecord? = null
        try {
            // The system audio capture needs the projection's virtual display to be active.
            runCatching { videoReady.await(2500, TimeUnit.MILLISECONDS) }
            if (!running) return
            val sampleRate = 48000
            val channels = 2
            if (audioChoice == AudioChoice.SYSTEM || audioChoice == AudioChoice.BOTH) {
                sysRec = runCatching { createSystemRecord(sampleRate) }.getOrNull()
            }
            if (audioChoice == AudioChoice.MIC || audioChoice == AudioChoice.BOTH) {
                micRec = runCatching { createMicRecord(sampleRate) }.getOrNull()
            }
            audioRecordSystem = sysRec
            audioRecordMic = micRec
            if (sysRec == null && micRec == null) {
                reportError("Could not capture audio. Check the microphone permission.")
                return
            }
            if (running) {
                runCatching { sysRec?.startRecording() }
                runCatching { micRec?.startRecording() }
            }

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val framesPerChunk = 1024
            val sysBuf = ShortArray(framesPerChunk * channels)
            val micBuf = ShortArray(framesPerChunk)
            val mixed = ShortArray(framesPerChunk * channels)
            val pcm = ByteBuffer.allocateDirect(framesPerChunk * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            val pcmShorts = pcm.asShortBuffer()
            var totalFrames = 0L

            while (running) {
                var sysFrames = 0
                var micFrames = 0
                val sys = sysRec
                val mic = micRec
                if (sys != null) {
                    val n = runCatching { sys.read(sysBuf, 0, sysBuf.size, AudioRecord.READ_BLOCKING) }.getOrDefault(0)
                    if (n > 0) sysFrames = n / channels
                }
                if (mic != null) {
                    val n = runCatching { mic.read(micBuf, 0, micBuf.size, AudioRecord.READ_BLOCKING) }.getOrDefault(0)
                    if (n > 0) micFrames = n
                }
                if (!running) break
                val frames = maxOf(sysFrames, micFrames)
                if (frames <= 0) continue

                for (i in 0 until frames) {
                    val sl = if (i < sysFrames && sys != null) sysBuf[i * 2].toInt() else 0
                    val sr = if (i < sysFrames && sys != null) sysBuf[i * 2 + 1].toInt() else 0
                    val mv = if (i < micFrames && mic != null) micBuf[i].toInt() else 0
                    mixed[i * 2] = (sl + mv).coerceIn(-32768, 32767).toShort()
                    mixed[i * 2 + 1] = (sr + mv).coerceIn(-32768, 32767).toShort()
                }

                val bytes = frames * channels * 2
                pcm.clear()
                pcmShorts.clear()
                pcmShorts.put(mixed, 0, frames * channels)
                pcm.position(0).limit(bytes)

                var inIdx = -1
                var waits = 0
                while (waits < 20 && running) {
                    inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) break
                    waits++
                }
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        inBuf.put(pcm)
                        val ptsUs = totalFrames * 1_000_000L / sampleRate
                        codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0)
                        totalFrames += frames.toLong()
                    }
                }
                drainAudio(codec, info, false)
            }

            var eosQueued = false
            var guard = 0
            while (!eosQueued && guard < 20) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    codec.queueInputBuffer(
                        inIdx, 0, 0,
                        totalFrames * 1_000_000L / sampleRate,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    eosQueued = true
                }
                guard++
            }
            drainAudio(codec, info, true)
        } catch (t: Throwable) {
            reportError("Audio recording failed: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { sysRec?.stop() }
            runCatching { sysRec?.release() }
            runCatching { micRec?.stop() }
            runCatching { micRec?.release() }
            audioRecordSystem = null
            audioRecordMic = null
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo, untilEos: Boolean) {
        var idle = 0
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                muxer.setAudioFormat(codec.outputFormat)
            } else if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)
                if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    muxer.writeAudio(buf, info)
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEos) return
                idle++
                if (idle > 300) return
            } else {
                return
            }
        }
    }
}
