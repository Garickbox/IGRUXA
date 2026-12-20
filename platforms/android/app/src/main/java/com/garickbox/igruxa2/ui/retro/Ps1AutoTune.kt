package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import com.garickbox.igruxa2.runtime.DeviceTier
import com.garickbox.igruxa2.runtime.Thermals
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dual-engine PS1 Smart Auto-Tune (v5):
 * - Supports BOTH PCSX-ReARMed (fast NEON 2x) and SwanStation / DuckStation HD
 *   (Hardware OpenGL 1x..4x + PGXP + JINC2BinAlpha, with safe Software fallback).
 * - Unlocked TV ceiling: MAX_TV_LEVEL = MAX_LEVEL (4). No artificial level-2 cap;
 *   if hardware and stream hold, TV gets maximum quality too.
 * - Auto-detects PAL (50 Hz) vs NTSC (60 Hz) from observed rolling median FPS.
 * - 20s launch warm-up, 10s rolling median windows (skips menu/QR/Turbo).
 * - Never downgrades before 2 full minutes (120s) + 6 consecutive bad windows.
 * - Zero automatic `recreate()` during tuning. (Only a one-time safety fallback
 *   from SwanStation OpenGL -> Software if the GPU produces a black screen.)
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CONFIG_FILE = "ps1_autotune.json"
    private const val TUNING_VERSION = 5

    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 4
    const val MAX_TV_LEVEL = MAX_LEVEL // Unlocked: TV can reach full ULTRA HD if hardware holds

    // Observation timing: skip logos/loading, wait 2 full minutes before ever degrading
    const val WARMUP_MS = 20_000L
    const val WINDOW_MS = 10_000L
    private const val DOWNGRADE_COOLDOWN_MS = 120_000L
    private const val DOWNGRADE_BAD_WINDOWS = 6
    private const val UPGRADE_GOOD_WINDOWS = 3
    private const val OVERHEAT_CPU_C = 74f
    private const val OVERHEAT_BAT_C = 43f

    data class Record(
        val tuningVersion: Int,
        val enabled: Boolean,
        val manualDisabled: Boolean,
        val tierLabel: String,
        val previousCore: String?,
        val appliedCore: String?,
        val previousPreset: String?,
        val appliedPreset: String?,
        val qualityLevel: Int,
        val maxSafeLevel: Int,
        val tvMaxLevel: Int,
        val targetFps: Int, // 0 = auto-detect, 50 = PAL, 60 = NTSC
        val swanRenderer: String, // "OpenGL" | "Software"
        val swanFailed: Boolean,
        val goodStreak: Int,
        val badStreak: Int,
        val changes: List<String>,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("tuningVersion", tuningVersion)
            .put("enabled", enabled)
            .put("manualDisabled", manualDisabled)
            .put("tierLabel", tierLabel)
            .put("previousCore", previousCore ?: JSONObject.NULL)
            .put("appliedCore", appliedCore ?: JSONObject.NULL)
            .put("previousPreset", previousPreset ?: JSONObject.NULL)
            .put("appliedPreset", appliedPreset ?: JSONObject.NULL)
            .put("qualityLevel", qualityLevel)
            .put("maxSafeLevel", maxSafeLevel)
            .put("tvMaxLevel", tvMaxLevel)
            .put("targetFps", targetFps)
            .put("swanRenderer", swanRenderer)
            .put("swanFailed", swanFailed)
            .put("goodStreak", goodStreak)
            .put("badStreak", badStreak)
            .put("changes", JSONArray(changes))

        companion object {
            fun fromJson(o: JSONObject): Record {
                val arr = o.optJSONArray("changes") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }.filter { it.isNotBlank() }
                val lvl = o.optInt("qualityLevel", 3).coerceIn(MIN_LEVEL, MAX_LEVEL)
                return Record(
                    tuningVersion = o.optInt("tuningVersion", 1),
                    enabled = o.optBoolean("enabled", true),
                    manualDisabled = o.optBoolean("manualDisabled", false),
                    tierLabel = o.optString("tierLabel", ""),
                    previousCore = if (o.isNull("previousCore")) null else o.optString("previousCore").takeIf { it.isNotBlank() },
                    appliedCore = if (o.isNull("appliedCore")) null else o.optString("appliedCore").takeIf { it.isNotBlank() },
                    previousPreset = if (o.isNull("previousPreset")) null else o.optString("previousPreset").takeIf { it.isNotBlank() },
                    appliedPreset = if (o.isNull("appliedPreset")) null else o.optString("appliedPreset").takeIf { it.isNotBlank() },
                    qualityLevel = lvl,
                    maxSafeLevel = o.optInt("maxSafeLevel", MAX_LEVEL).coerceIn(MIN_LEVEL, MAX_LEVEL),
                    tvMaxLevel = o.optInt("tvMaxLevel", MAX_TV_LEVEL).coerceIn(MIN_LEVEL, MAX_TV_LEVEL),
                    targetFps = o.optInt("targetFps", 0),
                    swanRenderer = o.optString("swanRenderer", "OpenGL").ifBlank { "OpenGL" },
                    swanFailed = o.optBoolean("swanFailed", false),
                    goodStreak = o.optInt("goodStreak", 0),
                    badStreak = o.optInt("badStreak", 0),
                    changes = list,
                )
            }
        }
    }

    sealed class StepDecision {
        data object None : StepDecision()
        data class UpdateLive(val message: String, val level: Int, val shader: RetroShaderMode) : StepDecision()
    }

    private val sessionSamples = mutableMapOf<String, MutableList<Float>>()
    private val sessionLastChangeMs = mutableMapOf<String, Long>()

    fun beginSession(romId: String, nowMs: Long) {
        sessionSamples[romId] = mutableListOf()
        sessionLastChangeMs[romId] = nowMs
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context, romId: String): Record? {
        val raw = prefs(context).getString(KEY_PREFIX + romId, null) ?: return null
        return runCatching { Record.fromJson(JSONObject(raw)) }.getOrNull()
    }

    private fun save(context: Context, romId: String, record: Record?) {
        prefs(context).edit().apply {
            if (record == null) remove(KEY_PREFIX + romId)
            else putString(KEY_PREFIX + romId, record.toJson().toString())
        }.apply()
        mirrorAllToDisk(context)
    }

    private fun mirrorAllToDisk(context: Context) {
        val all = prefs(context).all
        val root = JSONObject()
        all.entries.sortedBy { it.key }.forEach { (k, v) ->
            if (k.startsWith(KEY_PREFIX) && v is String) {
                runCatching { root.put(k.removePrefix(KEY_PREFIX), JSONObject(v)) }
            }
        }
        LibrarySystemDirs.writeConfigJson(context, CONFIG_FILE, root.toString(2))
    }

    fun shaderForLevel(level: Int): RetroShaderMode = when {
        level <= 1 -> RetroShaderMode.SHARP
        level == 2 -> RetroShaderMode.CUT
        level == 3 -> RetroShaderMode.CUT2
        else -> RetroShaderMode.CUT3
    }

    private fun presetForLevel(level: Int): EnginePreset = when {
        level <= 0 -> EnginePreset.PERFORMANCE
        level == 1 -> EnginePreset.BALANCED
        else -> EnginePreset.GRAPHICS
    }

    fun swanResolutionScale(context: Context, renderer: String, level: Int): Int {
        if (renderer == "Software") return 1
        val cores = DeviceTier.coreCount()
        val lowEnd = DeviceTier.isLowEnd(context)
        return when {
            level >= 4 -> if (!lowEnd && cores >= 8) 4 else 3
            level == 3 -> if (!lowEnd && cores >= 8) 3 else 2
            level == 2 -> 2
            else -> 1
        }
    }

    private fun changesFor(
        context: Context,
        core: Ps1CoreChoice,
        level: Int,
        biosOk: Boolean,
        targetFps: Int,
        swanRenderer: String,
    ): List<String> {
        if (core == Ps1CoreChoice.SWANSTATION) {
            val isSoft = swanRenderer == "Software"
            val scale = swanResolutionScale(context, swanRenderer, level)
            return buildList {
                add(if (isSoft) "DuckStation/Swan SW" else "DuckStation/Swan GL")
                if (!isSoft) {
                    add("${scale}× HD")
                    if (level >= 3) add("PGXP+JINC2")
                    if (level >= 4) add("PGXP Color")
                } else {
                    add("1× SW (без чёрного экрана)")
                }
                if (level >= 2) add("TrueColor+Chroma")
                add("шейдер → ${shaderForLevel(level).label}")
                if (targetFps == 50) add("PAL 50Hz") else if (targetFps == 60) add("NTSC 60Hz")
                if (biosOk) add("BIOS: MD5/OK") else add("BIOS: авто")
            }
        }
        return when {
            level <= 0 -> listOf("PCSX-ReARMed", "frameskip → auto", "NEON 2× → выкл", "шейдер → Sharp")
            level == 1 -> listOf("PCSX-ReARMed", "frameskip → выкл", "dither → вкл", "шейдер → Sharp")
            level == 2 -> listOf("PCSX-ReARMed", "NEON 2× (no_main)", "потоки → вкл", "шейдер → CUT")
            level == 3 -> listOf("PCSX-ReARMed", "NEON 2× полный", "psxclock → 85", "SPU cubic+reverb", "шейдер → CUT2")
            else -> buildList {
                add("PCSX-ReARMed ULTRA")
                add("NEON 2× полный")
                add("psxclock → 100")
                add("dither → выкл")
                add("SPU cubic+reverb")
                add("шейдер → CUT3")
                if (targetFps == 50) add("PAL 50Hz") else if (targetFps == 60) add("NTSC 60Hz")
                if (biosOk) add("BIOS: MD5/OK") else add("BIOS: HLE")
            }
        }
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
    }

    private fun resolveCoreChoice(context: Context, id: String?): Ps1CoreChoice {
        val wanted = Ps1CoreChoice.fromId(id)
        if (wanted.available(context)) return wanted
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    private fun defaultSwanRenderer(context: Context): String =
        if (DeviceTier.isLowEnd(context)) "Software" else "OpenGL"

    private fun startLevelForDevice(context: Context): Pair<Int, String> {
        val lowEnd = DeviceTier.isLowEnd(context)
        val cores = DeviceTier.coreCount()
        val soc = DeviceTier.socModel()
        val level = when {
            lowEnd -> 1
            cores >= 8 -> 3
            cores >= 6 -> 2
            else -> 1
        }
        val label = when {
            lowEnd -> "Эконом ($cores ядер · $soc)"
            level >= 3 -> "Ультра HD ($cores ядер · $soc)"
            level == 2 -> "HD ($cores ядер · $soc)"
            else -> "Баланс ($cores ядер · $soc)"
        }
        return level to label
    }

    fun ensureApplied(context: Context, romId: String): Record {
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        load(context, romId)?.let { existing ->
            val activeCore = resolveCoreChoice(context, existing.appliedCore ?: RetroDiagnostics.getPs1CoreChoice(context).id)
            // Heal older records (e.g. v4 artificial tvMaxLevel=2 or old 49 fps downgrade)
            if (existing.enabled && !existing.manualDisabled && (existing.tuningVersion < TUNING_VERSION || existing.tvMaxLevel < MAX_TV_LEVEL)) {
                val (healedLevel, tierLabel) = startLevelForDevice(context)
                val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) {
                    if (existing.swanFailed) "Software" else defaultSwanRenderer(context)
                } else existing.swanRenderer
                val healed = existing.copy(
                    tuningVersion = TUNING_VERSION,
                    tierLabel = tierLabel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(healedLevel).id,
                    qualityLevel = maxOf(existing.qualityLevel, healedLevel).coerceIn(MIN_LEVEL, MAX_LEVEL),
                    maxSafeLevel = MAX_LEVEL,
                    tvMaxLevel = MAX_TV_LEVEL,
                    targetFps = existing.targetFps,
                    swanRenderer = renderer,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(context, activeCore, maxOf(existing.qualityLevel, healedLevel).coerceIn(MIN_LEVEL, MAX_LEVEL), biosOk, existing.targetFps, renderer),
                )
                save(context, romId, healed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune v5: обновлён (${activeCore.label}, ТВ потолок ур.$MAX_TV_LEVEL, старт ур.${healed.qualityLevel})")
                return healed
            }
            return existing
        }

        val (startLevel, tierLabel) = startLevelForDevice(context)
        val preferred = RetroDiagnostics.getPs1CoreChoice(context)
        val renderer = defaultSwanRenderer(context)
        val record = Record(
            tuningVersion = TUNING_VERSION,
            enabled = true,
            manualDisabled = false,
            tierLabel = tierLabel,
            previousCore = preferred.id,
            appliedCore = preferred.id,
            previousPreset = RetroDisplayController.getPreset(context).id,
            appliedPreset = presetForLevel(startLevel).id,
            qualityLevel = startLevel,
            maxSafeLevel = MAX_LEVEL,
            tvMaxLevel = MAX_TV_LEVEL,
            targetFps = 0,
            swanRenderer = renderer,
            swanFailed = false,
            goodStreak = 0,
            badStreak = 0,
            changes = changesFor(context, preferred, startLevel, biosOk, 0, renderer),
        )
        save(context, romId, record)
        return record
    }

    /**
     * Switches PS1 core while keeping Smart Auto-Tune v5 ENABLED for the new core.
     */
    fun switchCore(context: Context, romId: String, nextCore: Ps1CoreChoice): Record {
        RetroDiagnostics.setPs1CoreChoice(context, nextCore)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val (startLevel, tierLabel) = startLevelForDevice(context)
        val renderer = if (nextCore == Ps1CoreChoice.SWANSTATION) defaultSwanRenderer(context) else "OpenGL"
        val prev = load(context, romId)
        val updated = Record(
            tuningVersion = TUNING_VERSION,
            enabled = true,
            manualDisabled = false,
            tierLabel = tierLabel,
            previousCore = prev?.previousCore ?: nextCore.id,
            appliedCore = nextCore.id,
            previousPreset = prev?.previousPreset ?: RetroDisplayController.getPreset(context).id,
            appliedPreset = presetForLevel(startLevel).id,
            qualityLevel = startLevel,
            maxSafeLevel = MAX_LEVEL,
            tvMaxLevel = MAX_TV_LEVEL,
            targetFps = prev?.targetFps ?: 0,
            swanRenderer = renderer,
            swanFailed = false, // Allow fresh Hardware OpenGL attempt when user explicitly switches to DuckStation/Swan
            goodStreak = 0,
            badStreak = 0,
            changes = changesFor(context, nextCore, startLevel, biosOk, prev?.targetFps ?: 0, renderer),
        )
        save(context, romId, updated)
        sessionSamples.remove(romId)
        sessionLastChangeMs.remove(romId)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v5: смена движка → ${nextCore.label} (renderer=$renderer, ур.$startLevel, Автотюн ВКЛ)")
        return updated
    }

    /**
     * Called once by the black-screen watchdog if SwanStation OpenGL outputs pure black
     * frames or fails context creation on this device GPU.
     */
    fun markSwanOpenGlFailed(context: Context, romId: String, reason: String) {
        val rec = load(context, romId) ?: return
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val updated = rec.copy(
            swanRenderer = "Software",
            swanFailed = true,
            appliedCore = Ps1CoreChoice.SWANSTATION.id,
            goodStreak = 0,
            badStreak = 0,
            changes = changesFor(context, Ps1CoreChoice.SWANSTATION, rec.qualityLevel, biosOk, rec.targetFps, "Software"),
        )
        save(context, romId, updated)
        LibrarySystemDirs.appendLaunchLog(context, "DuckStation/Swan OpenGL: $reason → авто-откат на Software HD")
    }

    fun effectiveCore(context: Context, romId: String?): Ps1CoreChoice {
        if (!romId.isNullOrBlank()) {
            val rec = load(context, romId)
            if (rec != null && rec.enabled && !rec.manualDisabled && !rec.appliedCore.isNullOrBlank()) {
                return resolveCoreChoice(context, rec.appliedCore)
            }
        }
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    fun effectivePreset(context: Context, romId: String?): EnginePreset {
        if (romId.isNullOrBlank()) return RetroDisplayController.getPreset(context)
        val rec = load(context, romId)
        if (rec != null && rec.enabled && !rec.manualDisabled && rec.appliedPreset != null) {
            return EnginePreset.fromId(rec.appliedPreset)
        }
        return RetroDisplayController.getPreset(context)
    }

    fun effectiveQualityLevel(context: Context, romId: String?, tvStreaming: Boolean): Int {
        if (romId.isNullOrBlank()) {
            return when (RetroDisplayController.getPreset(context)) {
                EnginePreset.PERFORMANCE -> 0
                EnginePreset.BALANCED -> 1
                EnginePreset.GRAPHICS -> 3
            }
        }
        val rec = load(context, romId) ?: return 3
        if (!rec.enabled || rec.manualDisabled) {
            return when (RetroDisplayController.getPreset(context)) {
                EnginePreset.PERFORMANCE -> 0
                EnginePreset.BALANCED -> 1
                EnginePreset.GRAPHICS -> 3
            }
        }
        val cap = if (tvStreaming) rec.tvMaxLevel else rec.maxSafeLevel
        return rec.qualityLevel.coerceIn(MIN_LEVEL, cap)
    }

    fun effectiveShader(context: Context, romId: String?, tvStreaming: Boolean): RetroShaderMode {
        if (!romId.isNullOrBlank()) {
            val rec = load(context, romId)
            if (rec != null && rec.enabled && !rec.manualDisabled) {
                val lvl = effectiveQualityLevel(context, romId, tvStreaming)
                return shaderForLevel(lvl)
            }
        }
        return RetroDisplayController.getShader(context)
    }

    fun effectiveSwanRenderer(context: Context, romId: String?): String {
        if (DeviceTier.isLowEnd(context)) return "Software"
        if (romId.isNullOrBlank()) return "OpenGL"
        val rec = load(context, romId) ?: return "OpenGL"
        if (rec.swanFailed) return "Software"
        return when (rec.swanRenderer) {
            "Software" -> "Software"
            else -> "OpenGL"
        }
    }

    fun evaluateWindow(
        context: Context,
        romId: String,
        measuredFps: Float,
        tvStreaming: Boolean,
        nowMs: Long,
    ): StepDecision {
        val rec = load(context, romId) ?: return StepDecision.None
        if (!rec.enabled || rec.manualDisabled) return StepDecision.None
        if (measuredFps < 10f) return StepDecision.None

        val activeCore = resolveCoreChoice(context, rec.appliedCore ?: RetroDiagnostics.getPs1CoreChoice(context).id)
        val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) effectiveSwanRenderer(context, romId) else "OpenGL"

        val samples = sessionSamples.getOrPut(romId) { mutableListOf() }
        samples.add(measuredFps)
        if (samples.size > 6) samples.removeAt(0)
        val med = median(samples)

        var target = rec.targetFps
        if (measuredFps >= 55f) {
            target = 60
        } else if (target == 0 && samples.size >= 2 && med in 47f..52.5f) {
            target = 50
            LibrarySystemDirs.appendLaunchLog(context, "AutoTune: определена частота PAL 50Hz (медиана ${med.toInt()} fps — это норма)")
        }
        val effectiveTarget = if (target == 50) 50f else 60f
        val healthyFloor = effectiveTarget * 0.94f // 47.0 fps PAL / 56.4 fps NTSC
        val badFloor = effectiveTarget * 0.88f     // 44.0 fps PAL / 52.8 fps NTSC
        val severeFloor = effectiveTarget * 0.70f  // 35.0 fps PAL / 42.0 fps NTSC

        Thermals.poll(context, WINDOW_MS)
        val overheated = (Thermals.cpu != Thermals.NONE && Thermals.cpu >= OVERHEAT_CPU_C) ||
            (Thermals.battery != Thermals.NONE && Thermals.battery >= OVERHEAT_BAT_C)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val hardCap = if (tvStreaming) rec.tvMaxLevel else rec.maxSafeLevel
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, hardCap)
        val lastChange = sessionLastChangeMs.getOrPut(romId) { nowMs }
        val elapsedSinceChange = nowMs - lastChange

        val tag = if (tvStreaming) "ТВ-авто" else "Авто"
        val coreShort = if (activeCore == Ps1CoreChoice.SWANSTATION) {
            if (renderer == "Software") "Swan SW" else "Swan GL"
        } else "PCSX"
        val hz = if (target == 50) "PAL" else "NTSC"

        if (med >= healthyFloor && !overheated) {
            val newGood = rec.goodStreak + 1
            if (cur < hardCap && newGood >= UPGRADE_GOOD_WINDOWS) {
                val nextLevel = cur + 1
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(context, activeCore, nextLevel, biosOk, target, renderer),
                )
                save(context, romId, updated)
                sessionLastChangeMs[romId] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val extra = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") {
                    ", ${swanResolutionScale(context, renderer, nextLevel)}×"
                } else ""
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вверх $cur→$nextLevel (медиана ${med.toInt()} fps, $hz$extra, ${sh.label})")
                return StepDecision.UpdateLive("$tag ($coreShort): ур.$nextLevel (${sh.label}$extra)", nextLevel, sh)
            }
            save(context, romId, rec.copy(targetFps = target, goodStreak = newGood, badStreak = 0))
            return StepDecision.None
        }

        if (med < badFloor || overheated) {
            val newBad = rec.badStreak + 1
            val beautyFloor = if (!DeviceTier.isLowEnd(context) && DeviceTier.coreCount() >= 6 && med >= severeFloor && !overheated) 2 else MIN_LEVEL
            if (cur > beautyFloor && newBad >= DOWNGRADE_BAD_WINDOWS && elapsedSinceChange >= DOWNGRADE_COOLDOWN_MS) {
                val nextLevel = cur - 1
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    maxSafeLevel = if (tvStreaming) rec.maxSafeLevel else minOf(rec.maxSafeLevel, nextLevel),
                    tvMaxLevel = if (tvStreaming) minOf(rec.tvMaxLevel, nextLevel) else rec.tvMaxLevel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(context, activeCore, nextLevel, biosOk, target, renderer),
                )
                save(context, romId, updated)
                sessionLastChangeMs[romId] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val reason = if (overheated) "нагрев" else "медиана ${med.toInt()} fps за 2 мин"
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вниз $cur→$nextLevel ($reason, ${sh.label})")
                return StepDecision.UpdateLive("$tag ($coreShort): $reason → ур.$nextLevel (${sh.label})", nextLevel, sh)
            }
            save(context, romId, rec.copy(targetFps = target, goodStreak = 0, badStreak = newBad))
            return StepDecision.None
        }

        if (target != rec.targetFps) {
            save(context, romId, rec.copy(targetFps = target))
        }
        return StepDecision.None
    }

    fun markManualOverride(context: Context, romId: String) {
        val rec = load(context, romId) ?: return
        if (!rec.manualDisabled) {
            save(context, romId, rec.copy(enabled = false, manualDisabled = true))
        }
    }

    fun reset(context: Context, romId: String): Boolean {
        val rec = load(context, romId) ?: return false
        rec.previousCore?.let { prev ->
            RetroDiagnostics.setPs1CoreChoice(context, Ps1CoreChoice.fromId(prev))
        }
        rec.previousPreset?.let { prev ->
            RetroDisplayController.setPreset(context, EnginePreset.fromId(prev))
        }
        save(context, romId, null)
        sessionSamples.remove(romId)
        sessionLastChangeMs.remove(romId)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v5: сброшен вручную для $romId")
        return true
    }

    fun shortLabel(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return "Авто"
        val rec = load(context, romId) ?: return "Авто"
        if (!rec.enabled || rec.manualDisabled) return "Авто: вручную"
        val hz = when (rec.targetFps) {
            50 -> " PAL"
            60 -> " NTSC"
            else -> ""
        }
        return "Авто ${rec.qualityLevel}/$MAX_LEVEL$hz"
    }

    fun describe(context: Context, romId: String): String {
        val rec = load(context, romId) ?: return "Автоподстройка не запускалась"
        if (rec.manualDisabled) return "Отключена (ручная настройка)"
        val active = resolveCoreChoice(context, rec.appliedCore)
        val extra = if (active == Ps1CoreChoice.SWANSTATION) " [${effectiveSwanRenderer(context, romId)}]" else ""
        return "${rec.tierLabel}$extra [ур.${rec.qualityLevel}/$MAX_LEVEL, ТВ до ${rec.tvMaxLevel}/$MAX_LEVEL]: ${rec.changes.joinToString(", ")}"
    }
}
