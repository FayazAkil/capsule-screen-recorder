package com.capsule.recorder

import android.content.Context

class RecorderPrefs(context: Context) {
    private val sp = context.getSharedPreferences("recorder_prefs", Context.MODE_PRIVATE)

    var width: Int
        get() = sp.getInt("width", 1080)
        set(value) = sp.edit().putInt("width", value).apply()

    var mime: String
        get() = sp.getString("mime", MIME_HEVC) ?: MIME_HEVC
        set(value) = sp.edit().putString("mime", value).apply()

    var quality: Quality
        get() = runCatching {
            Quality.valueOf(sp.getString("quality", Quality.MEDIUM.name) ?: Quality.MEDIUM.name)
        }.getOrDefault(Quality.MEDIUM)
        set(value) = sp.edit().putString("quality", value.name).apply()

    var audio: AudioChoice
        get() = runCatching {
            AudioChoice.valueOf(sp.getString("audio", AudioChoice.BOTH.name) ?: AudioChoice.BOTH.name)
        }.getOrDefault(AudioChoice.BOTH)
        set(value) = sp.edit().putString("audio", value.name).apply()
}
