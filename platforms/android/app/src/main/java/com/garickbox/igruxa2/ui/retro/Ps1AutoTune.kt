package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import com.garickbox.igruxa2.Thermals
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live PS1 Auto-Tune v3 (donor zero-restart contract):
 * - Always runs inside ONE core (PCSX-ReARMed) with zero mid-game `recreate()`.
 * - Auto-migrates stale Auto-Tune records that picked SwanStation (black HW GLES
 *   frames on LibretroDroid 0.13.2 / Adreno 619).
 * - Walks a 5-step beauty ladder (0..4) using real verified PCSX-ReARMed levers
 *   (NEON 2x + no_main, multi-thread DRC/GPU/SPU, psxclock, dithering, SPU cubic
 *   + reverb) paired with LibretroDroid shaders (Sharp -> CUT -> CUT2 -> CUT3).
 * - Separate TV profile keeps NEON 2x on CPU while capping fragment shader at CUT
 *   to preserve GPU headroom for the TV stream encoder.
 * - Mirrors every per-game record into `<romsDir>/system/config/ps1_autotune.json`.
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CONFIG_FILE = "ps1_autotune.json"

    // 0 = save FPS: frameskip=auto, no NEON 2x, Sharp
    // 1 = clean 1x: frameskip=off, dither=on, SPU gaussian, Sharp
    // 2 = light HD: NEON 2x (no_main), multi-thread, CUT
    // 3 = full HD:  NEON 2x (full), multi-thread, psxclock=85, SPU cubic+reverb, CUT2
    // 4 = ultra HD: NEON 2x (full), multi-thread, psxclock=100, dither=off, SPU cubic+reverb, CUT3
    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 4
    const val MAX_TV_LEVEL = 2
    private const val OVERHEAT_CPU_C = 72f
    private const val OVERHEAT_BAT_C = 42f

    data class Record(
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
        val swanRenderer: String,
        val swanFailed: Boolean,
        val goodStreak: Int,
        val changes: List<String>,
    ) {
        fun toJson(): JSONObject = JSONObject()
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
            .put("swanRenderer", swanRenderer)
            .put("swanFailed", swanFailed)
            .put("goodStreak", goodStreak)
            .put("changes", JSONArray(changes))

        companion object {
            fun fromJson(o: JSONObject): Record {
                val arr = o.optJSONArray("changes") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }.filter { it.isNotBlank() }
                val lvl = o.optInt("qualityLevel", 3).coerceIn(MIN_LEVEL, MAX_LEVEL)
                return Record(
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
                    swanRenderer = o.optString("swanRenderer", "Software").ifBlank { "Software" },
                    swanFailed = o.optBoolean("swanFailed", false),
                    goodStreak = o.optInt("goodStreak", 0),
                    changes = list,
                )
            }
        }
    }

    sealed class StepDecision {
        data object None : StepDecision()
        data class UpdateLive(val message: String, val level: Int, val shader: RetroShaderMode) : StepDecision()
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

    private fun changesFor(level: Int, biosOk: Boolean): List<String> = when {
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
            if (biosOk) add("BIOS: MD5/OK") else add("BIOS: HLE")
        }
    }

    fun ensureApplied(context: Context, romId: String): Record {
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        load(context, romId)?.let { existing ->
            // Auto-migrate stale Auto-Tune records away from SwanStation (black HW GLES screen).
            if (existing.enabled && !existing.manualDisabled && existing.appliedCore != Ps1CoreChoice.PCSX_REARMED.id) {
                val migratedLevel = existing.qualityLevel.coerceIn(3, MAX_LEVEL)
                val fixed = existing.copy(
                    appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                    appliedPreset = presetForLevel(migratedLevel).id,
                    qualityLevel = migratedLevel,
                    maxSafeLevel = MAX_LEVEL,
                    tvMaxLevel = MAX_TV_LEVEL,
                    swanRenderer = "Software",
                    goodStreak = 0,
                    changes = changesFor(migratedLevel, biosOk),
                )
                save(context, romId, fixed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune v3: авто-миграция на PCSX-ReARMed NEON 2x + ${shaderForLevel(migratedLevel).label} (без сбросов)")
                return fixed
            }
            return existing
        }

        val lowEnd = DeviceTier.isLowEnd(context)
        val cores = DeviceTier.coreCount()
        val soc = DeviceTier.socModel()
        val startLevel = when {
            lowEnd -> 1
            cores >= 8 -> 3 // Start crisp (NEON 2x + CUT2 + multi-thread); climbs live to 4 (CUT3)
            cores >= 6 -> 2
            else -> 1
        }
        val tierLabel = when {
            lowEnd -> "Эконом ($cores ядер · $soc)"
            startLevel >= 3 -> "Ультра HD ($cores ядер · $soc)"
            startLevel == 2 -> "HD ($cores ядер · $soc)"
            else -> "Баланс ($cores ядер · $soc)"
        }
        val record = Record(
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
            swanRenderer = "Software",
            swanFailed = false,
            goodStreak = 0,
            changes = changesFor(startLevel, biosOk),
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
     * Evaluates a rolling frame-rate window (~4s) together with donor [Thermals].
     * Always applies changes LIVE inside PCSX-ReARMed — never restarts the console.
     */
    fun evaluateWindow(context: Context, romId: String, measuredFps: Float, tvStreaming: Boolean): StepDecision {
        val rec = load(context, romId) ?: return StepDecision.None
        if (!rec.enabled || rec.manualDisabled) return StepDecision.None

        Thermals.poll(context, 4000L)
        val overheated = (Thermals.cpu != Thermals.NONE && Thermals.cpu >= OVERHEAT_CPU_C) ||
            (Thermals.battery != Thermals.NONE && Thermals.battery >= OVERHEAT_BAT_C)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val hardCap = if (tvStreaming) rec.tvMaxLevel.coerceAtMost(MAX_TV_LEVEL) else rec.maxSafeLevel
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, hardCap)
        val dropThreshold = if (tvStreaming) 54f else 50f
        val climbThreshold = if (tvStreaming) 58f else 56f

        if (measuredFps < dropThreshold || (overheated && cur > 1)) {
            if (cur <= MIN_LEVEL) return StepDecision.None
            val nextLevel = cur - 1
            val newCeil = (cur - 1).coerceAtLeast(MIN_LEVEL)
            val updated = rec.copy(
                qualityLevel = nextLevel,
                maxSafeLevel = if (tvStreaming) rec.maxSafeLevel else minOf(rec.maxSafeLevel, newCeil),
                tvMaxLevel = if (tvStreaming) minOf(rec.tvMaxLevel, newCeil) else rec.tvMaxLevel,
                appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                appliedPreset = presetForLevel(nextLevel).id,
                goodStreak = 0,
                changes = changesFor(nextLevel, biosOk),
            )
            save(context, romId, updated)
            val sh = shaderForLevel(nextLevel)
            val reason = if (overheated) "нагрев" else "${measuredFps.toInt()} fps"
            val tag = if (tvStreaming) "ТВ-авто" else "Авто"
            LibrarySystemDirs.appendLaunchLog(context, "$tag: на лету $cur→$nextLevel ($reason, ${sh.label})")
            return StepDecision.UpdateLive("$tag: $reason → ур.$nextLevel (${sh.label})", nextLevel, sh)
        }

        if (measuredFps >= climbThreshold && !overheated && cur < hardCap) {
            val streak = rec.goodStreak + 1
            if (streak < 2) {
                save(context, romId, rec.copy(goodStreak = streak))
                return StepDecision.None
            }
            val nextLevel = cur + 1
            val updated = rec.copy(
                qualityLevel = nextLevel,
                appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                appliedPreset = presetForLevel(nextLevel).id,
                goodStreak = 0,
                changes = changesFor(nextLevel, biosOk),
            )
            save(context, romId, updated)
            val sh = shaderForLevel(nextLevel)
            val tag = if (tvStreaming) "ТВ-авто" else "Авто"
            LibrarySystemDirs.appendLaunchLog(context, "$tag: на лету $cur→$nextLevel (${measuredFps.toInt()} fps, ${sh.label})")
            return StepDecision.UpdateLive("$tag: супер-картинка ур.$nextLevel (${sh.label})", nextLevel, sh)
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
        return "${rec.tierLabel} [ур.${rec.qualityLevel}/${rec.maxSafeLevel}]: ${rec.changes.joinToString(", ")}"
    }
}
