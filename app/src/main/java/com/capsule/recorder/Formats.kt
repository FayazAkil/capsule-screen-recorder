package com.capsule.recorder

import java.util.Locale

enum class Quality(val label: String, val baseBitrate: Int) {
    LOW("Low", 2_500_000),
    MEDIUM("Medium", 4_000_000),
    HIGH("High", 8_000_000)
}

enum class AudioChoice(val label: String) {
    BOTH("System + Mic"),
    SYSTEM("System"),
    MIC("Mic"),
    NONE("None")
}

const val MIME_HEVC = "video/hevc"
const val MIME_AVC = "video/avc"
const val RECORD_FPS = 30

fun bitrateFor(quality: Quality, width: Int): Int {
    val scale = (width / 1080f) * (width / 1080f)
    return (quality.baseBitrate * scale).toInt()
}

fun estimateMbPerMinute(videoBitrate: Int, hasAudio: Boolean): Int {
    val kbps = videoBitrate / 1000 + if (hasAudio) 128 else 0
    return Math.round(kbps * 60 / 8 / 1000.0).toInt()
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
