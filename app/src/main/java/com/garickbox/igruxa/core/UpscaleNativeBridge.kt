package com.garickbox.igruxa.core

import android.content.Context
import android.content.res.AssetManager

object UpscaleNativeBridge {

    data class PerfStats(
        val fps: Float,
        val emuAvgMs: Float,
        val emuMaxMs: Float,
        val glAvgMs: Float,
        val threadCpuAvgMs: Float = 0f,
        val prePresentAvgMs: Float = 0f,
        val runHz: Float = 0f,
        val hwActive: Boolean = false,
        val vulkanActive: Boolean = false,
        val ahbZeroCopy: Boolean = false,
        val glesSharedGuard: Boolean = false,
        val cpuPinned: Boolean = false
    )

    data class RawHardwareProbe(
        val totalCores: Int,
        val bigCores: Int,
        val maxFreqMhz: Int,
        val vkOk: Boolean,
        val vkMajor: Int,
        val vkMinor: Int,
        val vkVendor: Long,
        val gpuName: String
    )

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): Boolean {
        if (!loaded) {
            loaded = runCatching {
                System.loadLibrary("igruxa_upscale")
                true
            }.getOrElse {
                runCatching {
                    System.load("${context.applicationInfo.nativeLibraryDir}/libigruxa_upscale.so")
                    true
                }.getOrDefault(false)
            }
        }
        return loaded
    }

    fun initAssets(context: Context) {
        if (!ensureLoaded(context)) return
        runCatching { nativeSetAssetManager(context.assets) }
    }

    fun resetPerfStats(context: Context) {
        if (!ensureLoaded(context)) return
        runCatching { nativeResetPerfStats() }
    }

    fun probeHardwareProfile(context: Context): RawHardwareProbe? {
        if (!ensureLoaded(context)) return null
        val raw = runCatching { nativeProbeHardwareProfile() }.getOrNull()?.trim().orEmpty()
        if (raw.isBlank()) return null
        return parseHardwareProbeString(raw)
    }

    fun probeHardwareProfileRaw(context: Context): String {
        if (!ensureLoaded(context)) return ""
        return runCatching { nativeProbeHardwareProfile() }.getOrDefault("").trim()
    }

    fun parseHardwareProbeString(raw: String): RawHardwareProbe? {
        val parts = raw.split('|', limit = 7)
        if (parts.size < 7) return null
        val vkVerParts = parts[4].split('.')
        return RawHardwareProbe(
            totalCores = parts[0].toIntOrNull()?.coerceAtLeast(1) ?: return null,
            bigCores = parts[1].toIntOrNull()?.coerceAtLeast(1) ?: 1,
            maxFreqMhz = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            vkOk = parts[3].toIntOrNull() == 1,
            vkMajor = vkVerParts.getOrNull(0)?.toIntOrNull() ?: 0,
            vkMinor = vkVerParts.getOrNull(1)?.toIntOrNull() ?: 0,
            vkVendor = parts[5].toLongOrNull() ?: 0L,
            gpuName = parts[6].trim()
        )
    }

    fun getPerfStats(): PerfStats? {
        if (!loaded) return null
        val arr = runCatching { nativeGetPerfStats() }.getOrNull() ?: return null
        if (arr.size < 8) return null
        val flags = arr[7].toInt()
        return PerfStats(
            fps = arr[0].coerceAtLeast(0L) / 10f,
            emuAvgMs = arr[1].coerceAtLeast(0L) / 1000f,
            emuMaxMs = arr[2].coerceAtLeast(0L) / 1000f,
            glAvgMs = arr[3].coerceAtLeast(0L) / 1000f,
            threadCpuAvgMs = arr[4].coerceAtLeast(0L) / 1000f,
            prePresentAvgMs = arr[5].coerceAtLeast(0L) / 1000f,
            runHz = arr[6].coerceAtLeast(0L) / 10f,
            hwActive = (flags and 1) != 0,
            vulkanActive = (flags and 2) != 0,
            ahbZeroCopy = (flags and 4) != 0,
            glesSharedGuard = (flags and 8) != 0,
            cpuPinned = arr.size > 8 && arr[8] != 0L
        )
    }

    fun getRendererName(): String {
        if (!loaded) return ""
        return runCatching { nativeGetRendererName() }.getOrDefault("").trim()
    }

    fun getDebugSnapshot(): String {
        if (!loaded) return ""
        return runCatching { nativeGetDebugSnapshot() }.getOrDefault("").trim()
    }

    fun getFormattedLastError(): String {
        if (!loaded) return ""
        val raw = runCatching { nativeGetLastError() }.getOrDefault("").trim()
        if (raw.isBlank()) return ""
        val lower = raw.lowercase()
        return when {
            "valid ps2 bios" in lower || "bios" in lower ->
                "PCSX2 не нашёл подходящий BIOS PlayStation 2 в system/pcsx2/bios/ ($raw)."
            "system.cnf" in lower ->
                "В образе не найден файл SYSTEM.CNF (не PS2-диск или повреждена структура ISO9660)."
            "boot2" in lower ->
                "В SYSTEM.CNF нет параметра BOOT2= (вероятно, это диск PS1 или неполная сборка)."
            "failed to open chd" in lower || "chd" in lower && "fail" in lower ->
                "Не удалось открыть сжатый .chd образ ($raw)."
            "vulkan" in lower ->
                "Ошибка инициализации Vulkan: попробуйте переключить рендер на OpenGL ($raw)."
            "opengl" in lower || "3.1" in lower ->
                "Ошибка инициализации OpenGL ES 3.1: попробуйте переключить рендер на Vulkan или Software ($raw)."
            else -> raw
        }
    }

    @JvmStatic
    private external fun nativeSetAssetManager(assetManager: AssetManager?)

    @JvmStatic
    private external fun nativeResetPerfStats()

    @JvmStatic
    private external fun nativeProbeHardwareProfile(): String

    @JvmStatic
    private external fun nativeGetPerfStats(): LongArray

    @JvmStatic
    private external fun nativeGetRendererName(): String

    @JvmStatic
    private external fun nativeGetLastError(): String

    @JvmStatic
    private external fun nativeGetDebugSnapshot(): String
}
