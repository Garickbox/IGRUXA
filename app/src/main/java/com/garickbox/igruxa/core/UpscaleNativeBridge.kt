package com.garickbox.igruxa.core

import android.content.Context
import android.content.res.AssetManager

object UpscaleNativeBridge {

    data class PerfStats(
        val fps: Float,
        val emuAvgMs: Float,
        val emuMaxMs: Float,
        val glAvgMs: Float,
        val audioQueuedMs: Int,
        val audioDrops: Long,
        val audioRingActive: Boolean,
        val gameConfigBound: Boolean,
        val hwGlesActive: Boolean,
        val threadCpuAvgMs: Float = 0f,
        val prePresentAvgMs: Float = 0f,
        val runHz: Float = 0f,
        val eePct: Int = 100,
        val gsDrawPct: Int = 100,
        val ps2PerfMode: Int = 1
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

    fun setPs2PerfMode(context: Context, mode: Int) {
        if (!ensureLoaded(context)) return
        runCatching { nativeSetPs2PerfMode(mode.coerceIn(0, 2)) }
    }

    fun getPerfStats(): PerfStats? {
        if (!loaded) return null
        val arr = runCatching { nativeGetPerfStats() }.getOrNull() ?: return null
        if (arr.size < 7) return null
        val flags = arr[6].toInt()
        return PerfStats(
            fps = arr[0].coerceAtLeast(0L) / 10f,
            emuAvgMs = arr[1].coerceAtLeast(0L) / 1000f,
            emuMaxMs = arr[2].coerceAtLeast(0L) / 1000f,
            glAvgMs = arr[3].coerceAtLeast(0L) / 1000f,
            audioQueuedMs = arr[4].coerceAtLeast(0L).toInt(),
            audioDrops = arr[5].coerceAtLeast(0L),
            audioRingActive = (flags and 1) != 0,
            gameConfigBound = (flags and 2) != 0,
            hwGlesActive = (flags and 4) != 0,
            threadCpuAvgMs = if (arr.size > 7) arr[7].coerceAtLeast(0L) / 1000f else 0f,
            prePresentAvgMs = if (arr.size > 8) arr[8].coerceAtLeast(0L) / 1000f else 0f,
            runHz = if (arr.size > 9) arr[9].coerceAtLeast(0L) / 10f else 0f,
            eePct = if (arr.size > 10) arr[10].toInt().coerceIn(25, 100) else 100,
            gsDrawPct = if (arr.size > 11) arr[11].toInt().coerceIn(25, 100) else 100,
            ps2PerfMode = if (arr.size > 12) arr[12].toInt().coerceIn(0, 2) else 1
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
            "system.cnf" in lower -> "В образе не найден файл SYSTEM.CNF (не PS2-диск или повреждена структура ISO9660)."
            "boot2" in lower -> "В SYSTEM.CNF нет параметра BOOT2= (вероятно, это диск PS1 или неполная сборка)."
            "couldn't open executable" in lower || "reading elf" in lower ->
                "Не найден запускаемый файл игры, указанный в SYSTEM.CNF ($raw)."
            "not an executable elf" in lower || "elf" in lower ->
                "Загрузочный файл внутри образа не является PS2 ELF-исполняемым ($raw)."
            "failed to open chd" in lower -> "Не удалось открыть сжатый .chd образ ($raw)."
            else -> raw
        }
    }

    @JvmStatic
    private external fun nativeSetAssetManager(assetManager: AssetManager?)

    @JvmStatic
    private external fun nativeResetPerfStats()

    @JvmStatic
    private external fun nativeSetPs2PerfMode(mode: Int)

    @JvmStatic
    private external fun nativeGetPerfStats(): LongArray

    @JvmStatic
    private external fun nativeGetRendererName(): String

    @JvmStatic
    private external fun nativeGetLastError(): String

    @JvmStatic
    private external fun nativeGetDebugSnapshot(): String
}
