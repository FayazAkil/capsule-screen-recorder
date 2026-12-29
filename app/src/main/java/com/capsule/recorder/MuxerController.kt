package com.capsule.recorder

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer

/**
 * Thread-safe wrapper around MediaMuxer. The video and audio encoder threads both add
 * their track format here. The muxer starts as soon as all expected tracks are added.
 */
class MuxerController(private val outputFd: ParcelFileDescriptor, private val hasAudio: Boolean) {
    private val lock = Object()
    private var muxer: MediaMuxer? = runCatching {
        MediaMuxer(outputFd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }.getOrNull()
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var closed = false
    private var failed = muxer == null

    fun setVideoFormat(format: MediaFormat) {
        synchronized(lock) {
            if (closed || failed || muxer == null || videoTrack >= 0) return
            try {
                videoTrack = muxer!!.addTrack(format)
                maybeStart()
            } catch (t: Throwable) {
                failed = true
            }
            lock.notifyAll()
        }
    }

    fun setAudioFormat(format: MediaFormat) {
        synchronized(lock) {
            if (closed || failed || muxer == null || audioTrack >= 0) return
            try {
                audioTrack = muxer!!.addTrack(format)
                maybeStart()
            } catch (t: Throwable) {
                failed = true
            }
            lock.notifyAll()
        }
    }

    private fun maybeStart() {
        if (started || closed || failed) return
        if (videoTrack >= 0 && (!hasAudio || audioTrack >= 0)) {
            try {
                muxer?.start()
                started = true
            } catch (t: Throwable) {
                failed = true
            }
            lock.notifyAll()
        }
    }

    private fun awaitStarted(): Boolean {
        var waited = 0L
        while (!started && !closed && !failed && waited < 1500) {
            try {
                lock.wait(25)
            } catch (e: InterruptedException) {
                break
            }
            waited += 25
        }
        return started && !closed && !failed && muxer != null
    }

    fun writeVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            if (!awaitStarted()) return
            try {
                muxer?.writeSampleData(videoTrack, buffer, info)
            } catch (t: Throwable) {
                failed = true
            }
        }
    }

    fun writeAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            if (!awaitStarted()) return
            try {
                muxer?.writeSampleData(audioTrack, buffer, info)
            } catch (t: Throwable) {
                failed = true
            }
        }
    }

    fun finish(): Boolean {
        synchronized(lock) {
            if (closed) return false
            closed = true
            var ok = started && !failed && muxer != null
            if (ok) {
                ok = runCatching { muxer?.stop() }.isSuccess
            }
            runCatching { muxer?.release() }
            muxer = null
            runCatching { outputFd.close() }
            lock.notifyAll()
            return ok
        }
    }
}
