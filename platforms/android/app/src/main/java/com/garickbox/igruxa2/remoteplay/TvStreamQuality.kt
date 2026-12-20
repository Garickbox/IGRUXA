package com.garickbox.igruxa2.remoteplay

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit

enum class TvQualityPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val bitrateBps: Int,
) {
    P360("360p", "360p", 640, 360, 2_500_000),
    P480("480p", "480p", 854, 480, 4_000_000),
    P540("540p", "540p", 960, 540, 6_000_000),
    P720("720p", "720p", 1280, 720, 10_000_000),
    P900("900p", "900p", 1600, 900, 14_000_000),
    P1080("1080p", "1080p", 1920, 1080, 18_000_000),
    P1440("1440p", "2K", 2560, 1440, 28_000_000);

    fun next(): TvQualityPreset = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): TvQualityPreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: P720
    }
}

enum class TvBufferMode(val id: String, val label: String) {
    LOW_LATENCY("low_latency", "Мин. пинг"),
    SMOOTH("smooth", "Плавнее");

    fun next(): TvBufferMode = if (this == LOW_LATENCY) SMOOTH else LOW_LATENCY

    companion object {
        fun fromId(id: String?): TvBufferMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LOW_LATENCY
    }
}

object TvStreamQuality {
    private const val PREFS = "igruxa_tv_stream"
    private const val KEY_PRESET = "preset"
    private const val KEY_FPS = "fps"
    private const val KEY_BUFFER = "buffer"

    val presetState = mutableStateOf(TvQualityPreset.P720)
    val fpsState = mutableIntStateOf(60)
    val bufferState = mutableStateOf(TvBufferMode.LOW_LATENCY)

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        presetState.value = TvQualityPreset.fromId(prefs.getString(KEY_PRESET, TvQualityPreset.P720.id))
        fpsState.intValue = if (prefs.getInt(KEY_FPS, 60) == 30) 30 else 60
        bufferState.value = TvBufferMode.fromId(prefs.getString(KEY_BUFFER, TvBufferMode.LOW_LATENCY.id))
        loaded = true
    }

    fun setPreset(context: Context, preset: TvQualityPreset) {
        ensureLoaded(context)
        presetState.value = preset
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_PRESET, preset.id)
        }
    }

    fun setFps(context: Context, fps: Int) {
        ensureLoaded(context)
        val safe = if (fps == 30) 30 else 60
        fpsState.intValue = safe
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_FPS, safe)
        }
    }

    fun setBufferMode(context: Context, mode: TvBufferMode) {
        ensureLoaded(context)
        bufferState.value = mode
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_BUFFER, mode.id)
        }
    }

    fun summary(): String = "${presetState.value.label} · ${fpsState.intValue} FPS"
}
