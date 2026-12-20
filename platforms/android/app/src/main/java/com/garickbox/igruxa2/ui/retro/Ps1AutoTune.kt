package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import com.garickbox.igruxa2.Thermals
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live PS1 Auto-Tune v4 (donor observation contract, zero restarts):
 * - Runs strictly inside ONE core (PCSX-ReARMed) with zero `recreate()`.
 * - Auto-detects PAL (50 Hz) vs NTSC (60 Hz) from observed frame rate so
 *   49 fps on PAL titles is treated as ~98% full speed, never as lag.
 * - Uses donor-style warm-up (20s), 10s usable windows (skips menu/turbo),
 *   and MEDIAN verdicts over a 2-minute downgrade observation window (6 bad
 *   windows) so loading screens and cutscenes never crush image quality.
 * - Protects non-low-end 6+/8-core phones with a NEON 2x beauty floor unless
 *   severe lag (< 70% of target) persists.
 * - Auto-heals records written by older versions (`tuningVersion < 4`).
 * - Mirrors per-game state into `<romsDir>/system/config/ps1_autotune.json`.
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CONFIG_FILE = "ps1_autotune.json"
    private const val TUNING_VERSION = 4

    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 4
    const val MAX_TV_LEVEL = 2

    // Donor-style patience timings
    const val WARMUP_MS = 20_000L
    const val WINDOW_MS = 10_000L
    private const val DOWNGRADE_COOLDOWN_MS = 120_000L // At least 2 minutes before lowering quality
    private const val DOWNGRADE_BAD_WINDOWS = 6        // 6 x 10s = 60s sustained bad median
    private const val UPGRADE_GOOD_WINDOWS = 3         // 3 x 10s = 30s steady cool headroom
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
        val swanRenderer: String,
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
                    swanRenderer = o.optString("swanRenderer", "Software").ifBlank { "Software" },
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

    // Per-session in-memory rolling FPS samples for median verdicts (like donor AutoTuneSampler)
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
            if (record == null) remove(KEY_PREFIX + romId) else putString(KEY_PREFIX + romId, record.toJson().toString())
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

    private fun changesFor(level: Int, biosOk: Boolean, targetFps: Int): List<String> = when {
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

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
    }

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
            // Heal poisoned records from older versions (e.g. PAL 49 fps wrongly degraded to 0/0).
            if (existing.enabled && !existing.manualDisabled && (existing.tuningVersion < TUNING_VERSION || existing.appliedCore != Ps1CoreChoice.PCSX_REARMED.id)) {
                val (healedLevel, tierLabel) = startLevelForDevice(context)
                val healed = existing.copy(
                    tuningVersion = TUNING_VERSION,
                    tierLabel = tierLabel,
                    appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                    appliedPreset = presetForLevel(healedLevel).id,
                    qualityLevel = healedLevel,
                    maxSafeLevel = MAX_LEVEL,
                    tvMaxLevel = MAX_TV_LEVEL,
                    targetFps = 0,
                    swanRenderer = "Software",
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(healedLevel, biosOk, 0),
                )
                save(context, romId, healed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune v4: сброс старого потолка → ур.$healedLevel (PAL 50Hz / 2 мин тест)")
                return healed
            }
            return existing
        }

        val (startLevel, tierLabel) = startLevelForDevice(context)
        val record = Record(
            tuningVersion = TUNING_VERSION,
            enabled = true,
            manualDisabled = false,
            tierLabel = tierLabel,
            previousCore = RetroDiagnostics.getPs1CoreChoice(context).id,
            appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
            previousPreset = RetroDisplayController.getPreset(context).id,
            appliedPreset = presetForLevel(startLevel).id,
            qualityLevel = startLevel,
            maxSafeLevel = MAX_LEVEL,
            tvMaxLevel = MAX_TV_LEVEL,
            targetFps = 0,
            swanRenderer = "Software",
            swanFailed = false,
            goodStreak = 0,
            badStreak = 0,
            changes = changesFor(startLevel, biosOk, 0),
        )
        save(context, romId, record)
        return record
    }

    fun effectiveCore(context: Context, romId: String?): Ps1CoreChoice {
        if (!romId.isNullOrBlank()) {
            val rec = load(context, romId)
            if (rec != null && rec.enabled && !rec.manualDisabled) {
                return Ps1CoreChoice.PCSX_REARMED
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
        val cap = if (tvStreaming) rec.tvMaxLevel.coerceAtMost(MAX_TV_LEVEL) else rec.maxSafeLevel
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
        if (romId.isNullOrBlank()) return "Software"
        val saved = load(context, romId)?.swanRenderer
        return if (saved.isNullOrBlank() || saved == "Auto") "Software" else saved
    }

    /**
     * Evaluates a 10s usable window with donor-style median logic:
     * - Auto-detects PAL (50 Hz) vs NTSC (60 Hz)
     * - Never downgrades before 2 full minutes (120s) + 6 consecutive bad windows
     * - Protects 8-core devices with a NEON 2x floor (level 2) unless severe lag
     */
    fun evaluateWindow(
        context: Context,
        romId: String,
        measuredFps: Float,
        tvStreaming: Boolean,
        nowMs: Long,
    ): StepDecision {
        val rec = load(context, romId) ?: return StepDecision.None
        if (!rec.enabled || rec.manualDisabled) return StepDecision.None
        if (measuredFps < 10f) return StepDecision.None // Ignore paused/blank/disc-swap pauses

        val samples = sessionSamples.getOrPut(romId) { mutableListOf() }
        samples.add(measuredFps)
        if (samples.size > 6) samples.removeAt(0)
        val med = median(samples)

        // Detect PAL (50 Hz) vs NTSC (60 Hz) dynamically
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
        val hardCap = if (tvStreaming) rec.tvMaxLevel.coerceAtMost(MAX_TV_LEVEL) else rec.maxSafeLevel
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, hardCap)
        val lastChange = sessionLastChangeMs.getOrPut(romId) { nowMs }
        val elapsedSinceChange = nowMs - lastChange

        // If game is healthy (including PAL 49 fps!), reset bad streak and consider climbing
        if (med >= healthyFloor && !overheated) {
            val newGood = rec.goodStreak + 1
            if (cur < hardCap && newGood >= UPGRADE_GOOD_WINDOWS) {
                val nextLevel = cur + 1
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(nextLevel, biosOk, target),
                )
                save(context, romId, updated)
                sessionLastChangeMs[romId] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val tag = if (tvStreaming) "ТВ-авто" else "Авто"
                val hz = if (target == 50) "PAL" else "NTSC"
                LibrarySystemDirs.appendLaunchLog(context, "$tag: вверх $cur→$nextLevel (медиана ${med.toInt()} fps, $hz, ${sh.label})")
                return StepDecision.UpdateLive("$tag: супер-картинка ур.$nextLevel (${sh.label})", nextLevel, sh)
            }
            save(context, romId, rec.copy(targetFps = target, goodStreak = newGood, badStreak = 0))
            return StepDecision.None
        }

        // Only downgrade after sustained observation (2+ minutes + 6 consecutive bad 10s windows)
        if (med < badFloor || overheated) {
            val newBad = rec.badStreak + 1
            val beautyFloor = if (!DeviceTier.isLowEnd(context) && DeviceTier.coreCount() >= 6 && med >= severeFloor && !overheated) 2 else MIN_LEVEL
            if (cur > beautyFloor && newBad >= DOWNGRADE_BAD_WINDOWS && elapsedSinceChange >= DOWNGRADE_COOLDOWN_MS) {
                val nextLevel = cur - 1
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    maxSafeLevel = if (tvStreaming) rec.maxSafeLevel else minOf(rec.maxSafeLevel, nextLevel),
                    tvMaxLevel = if (tvStreaming) minOf(rec.tvMaxLevel, nextLevel) else rec.tvMaxLevel,
                    appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(nextLevel, biosOk, target),
                )
                save(context, romId, updated)
                sessionLastChangeMs[romId] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val reason = if (overheated) "нагрев" else "медиана ${med.toInt()} fps за 2 мин"
                val tag = if (tvStreaming) "ТВ-авто" else "Авто"
                LibrarySystemDirs.appendLaunchLog(context, "$tag: вниз $cur→$nextLevel ($reason, ${sh.label})")
                return StepDecision.UpdateLive("$tag: $reason → ур.$nextLevel (${sh.label})", nextLevel, sh)
            }
            save(context, romId, rec.copy(targetFps = target, goodStreak = 0, badStreak = newBad))
            return StepDecision.None
        }

        // Middle deadband (88%..94% of target): hold steady, no oscillation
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
            val choice = Ps1CoreChoice.fromId(prev)
            if (choice.available(context)) RetroDiagnostics.setPs1CoreChoice(context, choice)
        }
        rec.previousPreset?.let { prev ->
            RetroDisplayController.setPreset(context, EnginePreset.fromId(prev))
        }
        sessionSamples.remove(romId)
        sessionLastChangeMs.remove(romId)
        save(context, romId, null)
        return true
    }

    fun shortLabel(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return "Авто"
        val rec = load(context, romId) ?: return "Авто"
        return if (rec.manualDisabled) "Авто: ручной" else "Авто: ур.${rec.qualityLevel}"
    }

    fun describe(context: Context, romId: String): String {
        val rec = load(context, romId) ?: return "Авто-подбор не применялся"
        if (rec.manualDisabled) return "Выкл (ручные настройки приоритетны)"
        val hz = if (rec.targetFps == 50) " · PAL 50Hz" else if (rec.targetFps == 60) " · NTSC 60Hz" else ""
        return "${rec.tierLabel} [ур.${rec.qualityLevel}/${rec.maxSafeLevel}$hz]: ${rec.changes.joinToString(", ")}"
    }
}
