package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import com.garickbox.igruxa2.Thermals
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Independent Dual-Engine PS1 Smart Auto-Tune (v6):
 * - You pick ANY engine per game (PCSX-ReARMed OR DuckStation / SwanStation).
 * - Each (game, engine) pair stores its OWN completely independent Auto-Tune
 *   profile (`game_<romId>__pcsx_rearmed` and `game_<romId>__swanstation`).
 * - Switching engines NEVER overwrites the other engine's profile and NEVER
 *   changes the global default core for other games.
 * - Neither engine ever jumps to the other automatically.
 * - Unlocked TV ceiling: MAX_TV_LEVEL = MAX_LEVEL (4).
 * - Auto-detects PAL (50 Hz) vs NTSC (60 Hz), 20s warm-up, 10s median windows,
 *   2-minute downgrade patience (6 bad windows), beauty floor on 6+/8-core.
 * - Zero automatic `recreate()` during tuning. (Only a one-time OpenGL -> Software
 *   fallback strictly inside SwanStation's own profile on black screen / GL error.)
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CORE_PREFIX = "core_"
    private const val CONFIG_FILE = "ps1_autotune.json"
    private const val TUNING_VERSION = 8

    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 4
    const val MAX_TV_LEVEL = MAX_LEVEL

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
        val swanLastReason: String = "",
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
            .put("swanLastReason", swanLastReason)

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
                    swanLastReason = o.optString("swanLastReason", ""),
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

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun profileKey(romId: String, core: Ps1CoreChoice): String = "${KEY_PREFIX}${romId}__${core.id}"
    private fun sessionKey(romId: String, core: Ps1CoreChoice): String = "${romId}__${core.id}"

    private fun resolveCoreChoice(context: Context, id: String?): Ps1CoreChoice {
        if (!id.isNullOrBlank()) {
            val wanted = Ps1CoreChoice.fromId(id)
            if (wanted.available(context)) return wanted
        }
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    private fun getSelectedCore(context: Context, romId: String): Ps1CoreChoice {
        val raw = prefs(context).getString(CORE_PREFIX + romId, null)
        if (!raw.isNullOrBlank()) return resolveCoreChoice(context, raw)
        // Migrate legacy flat record's core if present
        val legacyRaw = prefs(context).getString(KEY_PREFIX + romId, null)
        if (!legacyRaw.isNullOrBlank()) {
            val legacyCore = runCatching { Record.fromJson(JSONObject(legacyRaw)).appliedCore }.getOrNull()
            if (!legacyCore.isNullOrBlank()) {
                val resolved = resolveCoreChoice(context, legacyCore)
                prefs(context).edit().putString(CORE_PREFIX + romId, resolved.id).apply()
                return resolved
            }
        }
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    private fun setSelectedCore(context: Context, romId: String, core: Ps1CoreChoice) {
        prefs(context).edit().putString(CORE_PREFIX + romId, core.id).apply()
        mirrorAllToDisk(context)
    }

    fun beginSession(romId: String, nowMs: Long) {
        // Reset session counters cleanly for active game (both keys safe)
        sessionSamples.keys.filter { it.startsWith("${romId}__") || it == romId }.toList().forEach {
            sessionSamples[it] = mutableListOf()
            sessionLastChangeMs[it] = nowMs
        }
        val activeKey = romId
        sessionSamples[activeKey] = mutableListOf()
        sessionLastChangeMs[activeKey] = nowMs
    }

    private fun loadForCore(context: Context, romId: String, core: Ps1CoreChoice): Record? {
        val raw = prefs(context).getString(profileKey(romId, core), null)
        if (!raw.isNullOrBlank()) {
            return runCatching { Record.fromJson(JSONObject(raw)) }.getOrNull()
        }
        // One-time read migration from legacy flat key only if it belonged to this exact core
        val legacyRaw = prefs(context).getString(KEY_PREFIX + romId, null) ?: return null
        val legacy = runCatching { Record.fromJson(JSONObject(legacyRaw)) }.getOrNull() ?: return null
        val legacyCoreId = legacy.appliedCore ?: Ps1CoreChoice.PCSX_REARMED.id
        return if (legacyCoreId == core.id) legacy else null
    }

    fun load(context: Context, romId: String): Record? =
        loadForCore(context, romId, getSelectedCore(context, romId))

    private fun saveForCore(context: Context, romId: String, core: Ps1CoreChoice, record: Record?) {
        prefs(context).edit().apply {
            val key = profileKey(romId, core)
            if (record == null) remove(key)
            else putString(key, record.toJson().toString())
        }.apply()
        mirrorAllToDisk(context)
    }

    private fun mirrorAllToDisk(context: Context) {
        val all = prefs(context).all
        val root = JSONObject()
        all.entries.sortedBy { it.key }.forEach { (k, v) ->
            when {
                k.startsWith(CORE_PREFIX) && v is String -> root.put(k, v)
                k.startsWith(KEY_PREFIX) && v is String -> runCatching {
                    root.put(k.removePrefix(KEY_PREFIX), JSONObject(v))
                }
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
                    add("1× SW (OpenGL не стартовал)")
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
        val activeCore = getSelectedCore(context, romId)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        loadForCore(context, romId, activeCore)?.let { existing ->
            // Heal older records into v6 per-engine slot while preserving this engine's progress
            if (existing.tuningVersion < TUNING_VERSION || existing.tvMaxLevel < MAX_TV_LEVEL || existing.appliedCore != activeCore.id) {
                val (healedLevel, tierLabel) = startLevelForDevice(context)
                val targetLevel = if (existing.manualDisabled) {
                    existing.qualityLevel.coerceIn(MIN_LEVEL, MAX_LEVEL)
                } else {
                    maxOf(existing.qualityLevel, healedLevel).coerceIn(MIN_LEVEL, MAX_LEVEL)
                }
                val retryOpenGl = activeCore == Ps1CoreChoice.SWANSTATION && existing.tuningVersion < 8
                val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) {
                    if (retryOpenGl || !existing.swanFailed) defaultSwanRenderer(context) else "Software"
                } else existing.swanRenderer
                val healed = existing.copy(
                    tuningVersion = TUNING_VERSION,
                    tierLabel = tierLabel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(targetLevel).id,
                    qualityLevel = targetLevel,
                    maxSafeLevel = if (existing.manualDisabled) existing.maxSafeLevel else MAX_LEVEL,
                    tvMaxLevel = if (existing.manualDisabled) existing.tvMaxLevel else MAX_TV_LEVEL,
                    swanRenderer = renderer,
                    swanFailed = if (retryOpenGl) false else existing.swanFailed,
                    swanLastReason = if (retryOpenGl) "" else existing.swanLastReason,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(context, activeCore, targetLevel, biosOk, existing.targetFps, renderer),
                )
                saveForCore(context, romId, activeCore, healed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune v7 [${activeCore.label}]: профиль готов (renderer=$renderer, ур.${healed.qualityLevel}, ТВ до ур.${healed.tvMaxLevel})")
                return healed
            }
            return existing
        }

        val (startLevel, tierLabel) = startLevelForDevice(context)
        val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) defaultSwanRenderer(context) else "OpenGL"
        val record = Record(
            tuningVersion = TUNING_VERSION,
            enabled = true,
            manualDisabled = false,
            tierLabel = tierLabel,
            previousCore = activeCore.id,
            appliedCore = activeCore.id,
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
            changes = changesFor(context, activeCore, startLevel, biosOk, 0, renderer),
        )
        saveForCore(context, romId, activeCore, record)
        return record
    }

    /**
     * Switches PS1 core strictly for THIS game:
     * - Leaves the other engine's saved Auto-Tune profile completely untouched!
     * - Does NOT overwrite the global default core for other games!
     * - Initializes (or resumes) the chosen engine's own independent Auto-Tune profile!
     */
    fun switchCore(context: Context, romId: String, nextCore: Ps1CoreChoice): Record {
        setSelectedCore(context, romId, nextCore)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val existing = loadForCore(context, romId, nextCore)
        val rec = if (existing != null && !existing.manualDisabled) {
            // Resume this engine's own saved profile (if SwanStation OpenGL previously failed, allow fresh retry on explicit switch)
            val renderer = if (nextCore == Ps1CoreChoice.SWANSTATION) defaultSwanRenderer(context) else existing.swanRenderer
            existing.copy(
                tuningVersion = TUNING_VERSION,
                enabled = true,
                appliedCore = nextCore.id,
                swanRenderer = renderer,
                swanFailed = false,
                swanLastReason = "",
                goodStreak = 0,
                badStreak = 0,
                changes = changesFor(context, nextCore, existing.qualityLevel, biosOk, existing.targetFps, renderer),
            )
        } else {
            val (startLevel, tierLabel) = startLevelForDevice(context)
            val renderer = if (nextCore == Ps1CoreChoice.SWANSTATION) defaultSwanRenderer(context) else "OpenGL"
            Record(
                tuningVersion = TUNING_VERSION,
                enabled = true,
                manualDisabled = false,
                tierLabel = tierLabel,
                previousCore = nextCore.id,
                appliedCore = nextCore.id,
                previousPreset = RetroDisplayController.getPreset(context).id,
                appliedPreset = presetForLevel(startLevel).id,
                qualityLevel = startLevel,
                maxSafeLevel = MAX_LEVEL,
                tvMaxLevel = MAX_TV_LEVEL,
                targetFps = existing?.targetFps ?: 0,
                swanRenderer = renderer,
                swanFailed = false,
                goodStreak = 0,
                badStreak = 0,
                changes = changesFor(context, nextCore, startLevel, biosOk, existing?.targetFps ?: 0, renderer),
            )
        }
        saveForCore(context, romId, nextCore, rec)
        val sk = sessionKey(romId, nextCore)
        sessionSamples.remove(sk)
        sessionLastChangeMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v6: выбран ${nextCore.label} (отдельный профиль, ур.${rec.qualityLevel}, Автотюн ВКЛ)")
        return rec
    }

    /**
     * Strictly inside SwanStation's own profile: if OpenGL outputs black frames or errors,
     * switch renderer OpenGL -> Software HD once. NEVER touches PCSX-ReARMed.
     */
    fun markSwanOpenGlFailed(context: Context, romId: String, reason: String) {
        val core = Ps1CoreChoice.SWANSTATION
        val rec = loadForCore(context, romId, core) ?: return
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val updated = rec.copy(
            swanRenderer = "Software",
            swanFailed = true,
            swanLastReason = reason,
            appliedCore = core.id,
            goodStreak = 0,
            badStreak = 0,
            changes = changesFor(context, core, rec.qualityLevel, biosOk, rec.targetFps, "Software"),
        )
        saveForCore(context, romId, core, updated)
        LibrarySystemDirs.appendLaunchLog(context, "DuckStation/Swan OpenGL: $reason → авто-откат на Software HD")
    }

    fun markSwanOpenGlOk(context: Context, romId: String) {
        val core = Ps1CoreChoice.SWANSTATION
        val rec = loadForCore(context, romId, core) ?: return
        if (rec.swanFailed || rec.swanLastReason.isNotBlank() || rec.swanRenderer != "OpenGL") {
            saveForCore(context, romId, core, rec.copy(swanRenderer = "OpenGL", swanFailed = false, swanLastReason = ""))
        }
    }

    fun effectiveCore(context: Context, romId: String?): Ps1CoreChoice {
        if (!romId.isNullOrBlank()) return getSelectedCore(context, romId)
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
        val rec = loadForCore(context, romId, Ps1CoreChoice.SWANSTATION) ?: return "OpenGL"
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
        val activeCore = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, activeCore) ?: return StepDecision.None
        if (!rec.enabled || rec.manualDisabled) return StepDecision.None
        if (measuredFps < 10f) return StepDecision.None

        val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) effectiveSwanRenderer(context, romId) else "OpenGL"
        val sk = sessionKey(romId, activeCore)
        val samples = sessionSamples.getOrPut(sk) { mutableListOf() }
        samples.add(measuredFps)
        if (samples.size > 6) samples.removeAt(0)
        val med = median(samples)

        var target = rec.targetFps
        if (measuredFps >= 55f) {
            target = 60
        } else if (target == 0 && samples.size >= 2 && med in 47f..52.5f) {
            target = 50
            LibrarySystemDirs.appendLaunchLog(context, "AutoTune [${activeCore.label}]: определена частота PAL 50Hz (медиана ${med.toInt()} fps — это норма)")
        }
        val effectiveTarget = if (target == 50) 50f else 60f
        val healthyFloor = effectiveTarget * 0.94f
        val badFloor = effectiveTarget * 0.88f
        val severeFloor = effectiveTarget * 0.70f

        Thermals.poll(context, WINDOW_MS)
        val overheated = (Thermals.cpu != Thermals.NONE && Thermals.cpu >= OVERHEAT_CPU_C) ||
            (Thermals.battery != Thermals.NONE && Thermals.battery >= OVERHEAT_BAT_C)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val hardCap = if (tvStreaming) rec.tvMaxLevel else rec.maxSafeLevel
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, hardCap)
        val lastChange = sessionLastChangeMs.getOrPut(sk) { nowMs }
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
                saveForCore(context, romId, activeCore, updated)
                sessionLastChangeMs[sk] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val extra = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") {
                    ", ${swanResolutionScale(context, renderer, nextLevel)}×"
                } else ""
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вверх $cur→$nextLevel (медиана ${med.toInt()} fps, $hz$extra, ${sh.label})")
                return StepDecision.UpdateLive("$tag ($coreShort): ур.$nextLevel (${sh.label}$extra)", nextLevel, sh)
            }
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target, goodStreak = newGood, badStreak = 0))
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
                saveForCore(context, romId, activeCore, updated)
                sessionLastChangeMs[sk] = nowMs
                samples.clear()
                val sh = shaderForLevel(nextLevel)
                val reason = if (overheated) "нагрев" else "медиана ${med.toInt()} fps за 2 мин"
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вниз $cur→$nextLevel ($reason, ${sh.label})")
                return StepDecision.UpdateLive("$tag ($coreShort): $reason → ур.$nextLevel (${sh.label})", nextLevel, sh)
            }
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target, goodStreak = 0, badStreak = newBad))
            return StepDecision.None
        }

        if (target != rec.targetFps) {
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target))
        }
        return StepDecision.None
    }

    /**
     * Disables Auto-Tune strictly for the CURRENT active engine of this game.
     * The other engine's Auto-Tune profile stays untouched.
     */
    fun markManualOverride(context: Context, romId: String) {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: return
        if (!rec.manualDisabled) {
            saveForCore(context, romId, core, rec.copy(enabled = false, manualDisabled = true))
        }
    }

    /**
     * Resets Auto-Tune strictly for the CURRENT active engine of this game.
     * The other engine's saved profile remains untouched.
     */
    fun reset(context: Context, romId: String): Boolean {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: return false
        saveForCore(context, romId, core, null)
        val sk = sessionKey(romId, core)
        sessionSamples.remove(sk)
        sessionLastChangeMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v6 [${core.label}]: сброшен вручную для $romId")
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
        val active = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, active) ?: return "Автоподстройка не запускалась"
        if (rec.manualDisabled) return "Отключена для ${active.label} (ручная настройка)"
        val extra = if (active == Ps1CoreChoice.SWANSTATION) " [${effectiveSwanRenderer(context, romId)}]" else ""
        val failNote = if (active == Ps1CoreChoice.SWANSTATION && rec.swanFailed && rec.swanLastReason.isNotBlank()) " [причина SW: ${rec.swanLastReason}]" else ""
        return "${rec.tierLabel}$extra [ур.${rec.qualityLevel}/$MAX_LEVEL, ТВ до ${rec.tvMaxLevel}/$MAX_LEVEL]: ${rec.changes.joinToString(", ")}$failNote"
    }
}
