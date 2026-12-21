package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import com.garickbox.igruxa2.Thermals
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * PS1 Smart Auto-Tune v12 (igruxa_ui_v12) — 2-min calibration + auto-freeze + user pins:
 * - Zero artificial locks by SoC name, core count, or TV casting.
 *   Hardware info is ONLY a polite starting point; real FPS & thermals decide everything.
 * - Auto-Tune climbs freely up to level 6 (up to 6x 2K+, PGXP Ultra, JINC2, MSAA 2x, CUT2/CUT3)
 *   whenever FPS stays healthy and thermals stay cool — on both phone AND TV.
 * - Three Auto modes:
 *     * "balanced" (Авто · Баланс): scales resolution + filters + PGXP + shaders together.
 *     * "compact"  (Авто · Компакт + Фильтры): keeps resolution low (1x-2x) and throws all
 *       GPU headroom into upscalers/filters/PGXP/TrueColor/Chroma.
 *     * "hd"       (Авто · Чистое HD/2K): pushes resolution high (3x-6x) with light shaders.
 * - Every individual setting changed by the user pins ONLY that single parameter; Auto-Tune
 *   keeps optimizing all unpinned parameters around it. Selecting "Авто" unpins that item.
 * - When FPS drops under heavy pinned settings, Auto-Tune NEVER overwrites user pins — it
 *   emits StepDecision.Warning telling the player the phone cannot sustain the pinned setup.
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CORE_PREFIX = "core_"
    private const val CONFIG_FILE = "ps1_autotune.json"
    private const val TUNING_VERSION = 11
    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 6
    const val MAX_TV_LEVEL = MAX_LEVEL

    const val MODE_BALANCED = "balanced"
    const val MODE_COMPACT = "compact"
    const val MODE_HD = "hd"

    const val WARMUP_MS = 10_000L
    const val FAST_WINDOW_MS = 5_000L
    const val STEADY_WINDOW_MS = 10_000L
    const val CALIBRATION_DURATION_MS = 120_000L
    const val WINDOW_MS = FAST_WINDOW_MS
    private const val DOWNGRADE_COOLDOWN_MS = 12_000L
    private const val UPGRADE_COOLDOWN_MS = 25_000L
    private const val WARNING_COOLDOWN_MS = 45_000L
    private const val DOWNGRADE_BAD_WINDOWS = 2
    private const val UPGRADE_GOOD_WINDOWS = 6

    fun windowMsForElapsed(elapsedSinceStartMs: Long): Long =
        if (elapsedSinceStartMs < CALIBRATION_DURATION_MS) FAST_WINDOW_MS else STEADY_WINDOW_MS
    private const val OVERHEAT_CPU_C = 75f
    private const val OVERHEAT_BAT_C = 43.5f

    const val PIN_RES_SCALE = "resScale"
    const val PIN_TEX_FILTER = "texFilter"
    const val PIN_SHADER = "shader"
    const val PIN_PGXP = "pgxp"
    const val PIN_MSAA = "msaa"
    const val PIN_TRUE_COLOR = "trueColor"
    const val PIN_CHROMA = "chroma"
    const val PIN_WIDESCREEN = "widescreen"
    const val PIN_CROP_MODE = "cropMode"
    const val PIN_PCSX_ENH = "pcsxEnh"
    const val PIN_PCSX_SKIP = "pcsxSkip"
    const val PIN_PCSX_DITHER = "pcsxDither"
    const val PIN_PCSX_CLOCK = "pcsxClock"

    val HEAVY_SWAN_KEYS = setOf(
        PIN_RES_SCALE,
        PIN_TEX_FILTER,
        PIN_PGXP,
        PIN_MSAA,
        PIN_TRUE_COLOR,
        PIN_CHROMA,
        PIN_WIDESCREEN,
    )

    fun isHeavySwanKey(key: String): Boolean = key in HEAVY_SWAN_KEYS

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
        val autoMode: String = MODE_BALANCED,
        val pins: Map<String, String> = emptyMap(),
        val ceilingLevel: Int = -1, // -1 = unknown; >= 0 = max stable level found for this game/mode
        val locked: Boolean = false, // true = frozen settings, Auto-Tune stops touching this game
    ) {
        fun toJson(): JSONObject {
            val pinsObj = JSONObject()
            pins.forEach { (k, v) -> pinsObj.put(k, v) }
            return JSONObject()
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
                .put("autoMode", autoMode)
                .put("ceilingLevel", ceilingLevel)
                .put("locked", locked)
                .put("pins", pinsObj)
        }

        companion object {
            fun fromJson(o: JSONObject): Record {
                val arr = o.optJSONArray("changes") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }.filter { it.isNotBlank() }
                val pinsMap = mutableMapOf<String, String>()
                val pinsObj = o.optJSONObject("pins")
                if (pinsObj != null) {
                    val keys = pinsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = pinsObj.optString(k, "")
                        if (v.isNotBlank()) pinsMap[k] = v
                    }
                }
                return Record(
                    tuningVersion = o.optInt("tuningVersion", 1),
                    enabled = o.optBoolean("enabled", true),
                    manualDisabled = o.optBoolean("manualDisabled", false),
                    tierLabel = o.optString("tierLabel", ""),
                    previousCore = if (o.isNull("previousCore")) null else o.optString("previousCore").takeIf { it.isNotBlank() },
                    appliedCore = if (o.isNull("appliedCore")) null else o.optString("appliedCore").takeIf { it.isNotBlank() },
                    previousPreset = if (o.isNull("previousPreset")) null else o.optString("previousPreset").takeIf { it.isNotBlank() },
                    appliedPreset = if (o.isNull("appliedPreset")) null else o.optString("appliedPreset").takeIf { it.isNotBlank() },
                    qualityLevel = o.optInt("qualityLevel", 3).coerceIn(MIN_LEVEL, MAX_LEVEL),
                    maxSafeLevel = MAX_LEVEL, // Never permanently lock ceiling
                    tvMaxLevel = MAX_TV_LEVEL,
                    targetFps = o.optInt("targetFps", 0),
                    swanRenderer = o.optString("swanRenderer", "OpenGL").ifBlank { "OpenGL" },
                    swanFailed = o.optBoolean("swanFailed", false),
                    goodStreak = o.optInt("goodStreak", 0),
                    badStreak = o.optInt("badStreak", 0),
                    changes = list,
                    swanLastReason = o.optString("swanLastReason", ""),
                    autoMode = o.optString("autoMode", MODE_BALANCED).ifBlank { MODE_BALANCED },
                    pins = pinsMap,
                    ceilingLevel = o.optInt("ceilingLevel", -1),
                    locked = o.optBoolean("locked", false),
                )
            }
        }
    }

    sealed class StepDecision {
        data object None : StepDecision()
        data class UpdateLive(
            val message: String,
            val level: Int,
            val shader: RetroShaderMode,
            val isDowngrade: Boolean = false,
            val heavyChanged: Boolean = false,
        ) : StepDecision()
        data class Warning(val message: String) : StepDecision()
    }

    data class EffectiveSwan(
        val renderer: String,
        val scale: Int,
        val texFilter: String,
        val shader: RetroShaderMode,
        val pgxp: String, // "off" | "std" | "ultra"
        val msaa: String, // "1" | "2" | "4"
        val trueColor: Boolean,
        val chroma: Boolean,
        val widescreen: Boolean,
        val cropMode: String, // "None" | "Overscan" | "Borders"
    )

    data class EffectivePcsx(
        val enh: String, // "1x" | "2x_fast" | "2x_full"
        val skip: String, // "disabled" | "auto"
        val dither: String, // "enabled" | "disabled"
        val clock: String, // "auto" | "85" | "100"
        val shader: RetroShaderMode,
    )

    private val sessionSamples = mutableMapOf<String, MutableList<Float>>()
    private val sessionLastChangeMs = mutableMapOf<String, Long>()
    private val sessionLastWarningMs = mutableMapOf<String, Long>()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun profileKey(romId: String, core: Ps1CoreChoice): String = "${KEY_PREFIX}${romId}__${core.id}"
    private fun sessionKey(romId: String, core: Ps1CoreChoice): String = "$romId::${core.id}"

    fun getSelectedCore(context: Context, romId: String?): Ps1CoreChoice {
        val fallback = RetroDiagnostics.getPs1CoreChoice(context)
        if (romId.isNullOrBlank()) return fallback
        val savedId = prefs(context).getString(CORE_PREFIX + romId, null) ?: return fallback
        val picked = Ps1CoreChoice.fromId(savedId)
        return if (picked.available(context)) picked else fallback
    }

    fun setSelectedCore(context: Context, romId: String, core: Ps1CoreChoice) {
        prefs(context).edit().putString(CORE_PREFIX + romId, core.id).apply()
        mirrorAllToDisk(context)
    }

    fun beginSession(romId: String, nowMs: Long) {
        val keys = sessionSamples.keys.filter { it.startsWith("$romId::") }
        keys.forEach { k ->
            sessionSamples.remove(k)
            sessionLastChangeMs[k] = nowMs
            sessionLastWarningMs.remove(k)
        }
    }

    private fun loadForCore(context: Context, romId: String, core: Ps1CoreChoice): Record? {
        val raw = prefs(context).getString(profileKey(romId, core), null)
        if (!raw.isNullOrBlank()) {
            return runCatching { Record.fromJson(JSONObject(raw)) }.getOrNull()
        }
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

    fun autoModeLabel(mode: String): String = when (mode) {
        MODE_COMPACT -> "Плавность (FPS)"
        MODE_HD -> "Красота (HD+)"
        else -> "Баланс (720p)"
    }

    fun getAutoMode(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return MODE_BALANCED
        return load(context, romId)?.autoMode ?: MODE_BALANCED
    }

    fun getPin(context: Context, romId: String?, key: String): String? {
        if (romId.isNullOrBlank()) return null
        return load(context, romId)?.pins?.get(key)
    }

    fun pinCount(context: Context, romId: String?): Int {
        if (romId.isNullOrBlank()) return 0
        return load(context, romId)?.pins?.size ?: 0
    }

    fun setOverride(context: Context, romId: String, key: String, value: String?) {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: ensureApplied(context, romId)
        val nextPins = rec.pins.toMutableMap()
        if (value.isNullOrBlank()) nextPins.remove(key)
        else nextPins[key] = value
        val updated = rec.copy(
            enabled = true,
            manualDisabled = false,
            appliedCore = core.id,
            pins = nextPins,
            goodStreak = 0,
            badStreak = 0,
        )
        saveForCore(context, romId, core, updated)
        val sk = sessionKey(romId, core)
        sessionSamples.remove(sk)
        sessionLastWarningMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: ${if (value == null) "$key -> Авто" else "$key = $value (закреп)"}")
    }

    fun clearAllOverrides(context: Context, romId: String) {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: return
        saveForCore(context, romId, core, rec.copy(enabled = true, manualDisabled = false, pins = emptyMap(), goodStreak = 0, badStreak = 0, ceilingLevel = -1, locked = false))
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: сброс правок, потолка и заморозки -> Авто")
    }

    fun setAutoMode(context: Context, romId: String, mode: String) {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: ensureApplied(context, romId)
        val startLvl = when (mode) {
            MODE_COMPACT -> 2
            MODE_HD -> startLevelForDevice(context).first.coerceAtLeast(3)
            else -> startLevelForDevice(context).first.coerceAtLeast(3)
        }
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val renderer = if (core == Ps1CoreChoice.SWANSTATION) effectiveSwanRenderer(context, romId) else "OpenGL"
        val updated = rec.copy(
            enabled = true,
            manualDisabled = false,
            autoMode = mode,
            qualityLevel = startLvl,
            goodStreak = 0,
            badStreak = 0,
            ceilingLevel = -1,
            locked = false,
            changes = changesFor(context, core, startLvl, biosOk, rec.targetFps, renderer, mode, rec.pins),
        )
        saveForCore(context, romId, core, updated)
        val sk = sessionKey(romId, core)
        sessionSamples.remove(sk)
        sessionLastWarningMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: режим -> ${autoModeLabel(mode)}")
    }

    fun isLocked(context: Context, romId: String?): Boolean {
        if (romId.isNullOrBlank()) return false
        return load(context, romId)?.locked == true
    }

    fun setLocked(context: Context, romId: String, locked: Boolean, reason: String = "вручную") {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: ensureApplied(context, romId)
        if (rec.locked == locked) return
        saveForCore(context, romId, core, rec.copy(locked = locked, goodStreak = 0, badStreak = 0))
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: ${if (locked) "ЗАМОРОЖЕНО ($reason, ур.${rec.qualityLevel}/$MAX_LEVEL)" else "разморожено ($reason)"}")
    }

    fun toggleLocked(context: Context, romId: String): Boolean {
        val next = !isLocked(context, romId)
        setLocked(context, romId, next, "кнопка в меню")
        return next
    }

    fun autoFreezeAfterCalibration(context: Context, romId: String): Boolean {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: return false
        if (rec.locked || rec.manualDisabled) return false
        saveForCore(context, romId, core, rec.copy(locked = true, goodStreak = 0, badStreak = 0))
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: калибровка 2 мин завершена -> ЗАМОРОЖЕНО (ур.${rec.qualityLevel}/$MAX_LEVEL)")
        return true
    }

    fun shaderForLevel(level: Int, mode: String = MODE_BALANCED, isSwanGl: Boolean = false): RetroShaderMode = when {
        !isSwanGl -> when {
            level <= 1 -> RetroShaderMode.SHARP
            level == 2 -> RetroShaderMode.CUT
            level == 3 -> RetroShaderMode.CUT2
            else -> RetroShaderMode.CUT3
        }
        mode == MODE_COMPACT -> when {
            level <= 0 -> RetroShaderMode.OFF
            level == 1 -> RetroShaderMode.SHARP
            level == 2 -> RetroShaderMode.CUT
            level in 3..4 -> RetroShaderMode.CUT2
            else -> RetroShaderMode.CUT3
        }
        mode == MODE_HD -> when {
            level <= 0 -> RetroShaderMode.OFF
            else -> RetroShaderMode.SHARP
        }
        else -> when {
            level <= 2 -> RetroShaderMode.OFF
            level <= 4 -> RetroShaderMode.SHARP
            level == 5 -> RetroShaderMode.CUT
            else -> RetroShaderMode.CUT2
        }
    }

    private fun presetForLevel(level: Int): EnginePreset = when {
        level <= 0 -> EnginePreset.PERFORMANCE
        level == 1 -> EnginePreset.BALANCED
        else -> EnginePreset.GRAPHICS
    }

    private fun autoSwanScale(level: Int, mode: String): Int = when (mode) {
        MODE_COMPACT -> when {
            level <= 1 -> 2
            else -> 3 // Keep 720p whenever possible; shed shader first!
        }
        MODE_HD -> when {
            level <= 1 -> 2
            level == 2 -> 3
            level == 3 -> 3
            level == 4 -> 4
            level == 5 -> 5
            else -> 6
        }
        else -> when {
            level <= 0 -> 1
            level == 1 -> 2
            level == 2 -> 3
            level == 3 -> 3
            level == 4 -> 4
            level == 5 -> 5
            else -> 6
        }
    }

    private fun autoSwanFilter(level: Int, mode: String, warmupSafeFilter: Boolean): String {
        val raw = when (mode) {
            MODE_COMPACT -> when {
                level <= 1 -> "Nearest"
                level <= 3 -> "BilinearBinAlpha"
                else -> "JINC2BinAlpha"
            }
            MODE_HD -> when {
                level <= 2 -> "Nearest"
                level <= 5 -> "BilinearBinAlpha"
                else -> "JINC2BinAlpha"
            }
            else -> when {
                level <= 0 -> "Nearest"
                level == 1 -> "Bilinear"
                level <= 5 -> "BilinearBinAlpha"
                else -> "JINC2BinAlpha"
            }
        }
        return if (warmupSafeFilter && raw.startsWith("JINC2")) "BilinearBinAlpha" else raw
    }

    fun resolveSwan(
        context: Context,
        romId: String?,
        tvStreaming: Boolean = false,
        warmupSafeFilter: Boolean = false,
    ): EffectiveSwan {
        val rec = if (romId.isNullOrBlank()) null else loadForCore(context, romId, Ps1CoreChoice.SWANSTATION)
        val renderer = effectiveSwanRenderer(context, romId)
        val isSoft = renderer == "Software"
        val level = (rec?.qualityLevel ?: startLevelForDevice(context).first).coerceIn(MIN_LEVEL, MAX_LEVEL)
        val mode = rec?.autoMode ?: MODE_BALANCED
        val pins = rec?.pins ?: emptyMap()

        val scale = if (isSoft) 1 else (pins[PIN_RES_SCALE]?.toIntOrNull()?.coerceIn(1, 8) ?: autoSwanScale(level, mode))
        val texFilter = if (isSoft) "Nearest" else (pins[PIN_TEX_FILTER] ?: autoSwanFilter(level, mode, warmupSafeFilter))
        val shader = pins[PIN_SHADER]?.let { RetroShaderMode.fromId(it) } ?: shaderForLevel(level, mode, isSwanGl = !isSoft)
        val pgxp = if (isSoft) "off" else (pins[PIN_PGXP] ?: when {
            level <= 0 -> "off"
            level <= 5 -> "std"
            else -> "ultra"
        })
        val msaa = if (isSoft) "1" else (pins[PIN_MSAA] ?: if (level >= 6 && !tvStreaming) "2" else "1")
        val trueColor = pins[PIN_TRUE_COLOR]?.toBooleanStrictOrNull() ?: (level >= 2)
        val chroma = pins[PIN_CHROMA]?.toBooleanStrictOrNull() ?: (level >= 2)
        val widescreen = pins[PIN_WIDESCREEN]?.toBooleanStrictOrNull() ?: false
        val cropMode = pins[PIN_CROP_MODE] ?: "Overscan"
        return EffectiveSwan(renderer, scale, texFilter, shader, pgxp, msaa, trueColor, chroma, widescreen, cropMode)
    }

    fun resolvePcsx(context: Context, romId: String?, tvStreaming: Boolean = false): EffectivePcsx {
        val rec = if (romId.isNullOrBlank()) null else loadForCore(context, romId, Ps1CoreChoice.PCSX_REARMED)
        val level = (rec?.qualityLevel ?: startLevelForDevice(context).first).coerceIn(MIN_LEVEL, MAX_LEVEL)
        val mode = rec?.autoMode ?: MODE_BALANCED
        val pins = rec?.pins ?: emptyMap()

        val enh = pins[PIN_PCSX_ENH] ?: when {
            level <= 1 -> "1x"
            level == 2 -> "2x_fast"
            else -> "2x_full"
        }
        val skip = pins[PIN_PCSX_SKIP] ?: if (level <= 0) "auto" else "disabled"
        val dither = pins[PIN_PCSX_DITHER] ?: if (level <= 0 || level >= 4) "disabled" else "enabled"
        val clock = pins[PIN_PCSX_CLOCK] ?: when {
            level >= 4 -> "100"
            level == 3 -> "85"
            else -> "auto"
        }
        val shader = pins[PIN_SHADER]?.let { RetroShaderMode.fromId(it) } ?: shaderForLevel(level, mode, isSwanGl = false)
        return EffectivePcsx(enh, skip, dither, clock, shader)
    }

    fun swanResolutionScale(context: Context, renderer: String, level: Int): Int {
        if (renderer == "Software") return 1
        return autoSwanScale(level.coerceIn(MIN_LEVEL, MAX_LEVEL), MODE_BALANCED)
    }

    private fun changesFor(
        context: Context,
        core: Ps1CoreChoice,
        level: Int,
        biosOk: Boolean,
        targetFps: Int,
        swanRenderer: String,
        autoMode: String = MODE_BALANCED,
        pins: Map<String, String> = emptyMap(),
    ): List<String> {
        if (core == Ps1CoreChoice.SWANSTATION) {
            val isSoft = swanRenderer == "Software"
            val scale = if (isSoft) 1 else (pins[PIN_RES_SCALE]?.toIntOrNull() ?: autoSwanScale(level, autoMode))
            val filt = if (isSoft) "Nearest" else (pins[PIN_TEX_FILTER] ?: autoSwanFilter(level, autoMode, false))
            val sh = pins[PIN_SHADER]?.let { RetroShaderMode.fromId(it) } ?: shaderForLevel(level, autoMode, !isSoft)
            return buildList {
                add(if (isSoft) "Swan SW" else "Swan GL")
                add(if (isSoft) "1× SW" else "${scale}× HD")
                if (!isSoft) add(filt)
                add(sh.label)
                if (pins.isNotEmpty()) add("правок: ${pins.size}")
                if (targetFps == 50) add("PAL 50Hz") else if (targetFps == 60) add("NTSC 60Hz")
                add(if (biosOk) "BIOS OK" else "BIOS авто")
            }
        }
        val sh = pins[PIN_SHADER]?.let { RetroShaderMode.fromId(it) } ?: shaderForLevel(level, autoMode, false)
        return buildList {
            add("PCSX-ReARMed")
            add(if (level >= 2) "NEON 2×" else "1×")
            add(sh.label)
            if (pins.isNotEmpty()) add("правок: ${pins.size}")
            if (targetFps == 50) add("PAL 50Hz") else if (targetFps == 60) add("NTSC 60Hz")
            add(if (biosOk) "BIOS OK" else "BIOS HLE")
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
            level >= 3 -> "HD старт ($cores ядер · $soc)"
            level == 2 -> "Средний ($cores ядер · $soc)"
            else -> "Баланс ($cores ядер · $soc)"
        }
        return level to label
    }

    fun ensureApplied(context: Context, romId: String): Record {
        val activeCore = getSelectedCore(context, romId)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        loadForCore(context, romId, activeCore)?.let { existing ->
            if (existing.tuningVersion < TUNING_VERSION || existing.appliedCore != activeCore.id) {
                val (healedLevel, tierLabel) = startLevelForDevice(context)
                val clampedForV10 = if (existing.tuningVersion < TUNING_VERSION && existing.qualityLevel > healedLevel && healedLevel <= 3) healedLevel else existing.qualityLevel
                val targetLevel = clampedForV10.coerceIn(MIN_LEVEL, MAX_LEVEL)
                val retryOpenGl = activeCore == Ps1CoreChoice.SWANSTATION && existing.tuningVersion < TUNING_VERSION && existing.swanFailed
                val renderer = if (activeCore == Ps1CoreChoice.SWANSTATION) {
                    if (retryOpenGl || !existing.swanFailed) defaultSwanRenderer(context) else "Software"
                } else existing.swanRenderer
                val healed = existing.copy(
                    tuningVersion = TUNING_VERSION,
                    enabled = true,
                    manualDisabled = false,
                    tierLabel = tierLabel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(targetLevel).id,
                    qualityLevel = targetLevel,
                    maxSafeLevel = MAX_LEVEL,
                    tvMaxLevel = MAX_TV_LEVEL,
                    swanRenderer = renderer,
                    swanFailed = if (retryOpenGl) false else existing.swanFailed,
                    swanLastReason = if (retryOpenGl) "" else existing.swanLastReason,
                    goodStreak = 0,
                    badStreak = 0,
                    ceilingLevel = -1,
                    locked = false,
                    changes = changesFor(context, activeCore, targetLevel, biosOk, existing.targetFps, renderer, existing.autoMode, existing.pins),
                )
                saveForCore(context, romId, activeCore, healed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${activeCore.label}]: старт renderer=$renderer, ур.$targetLevel/$MAX_LEVEL, режим=${autoModeLabel(healed.autoMode)}")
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

    fun switchCore(context: Context, romId: String, nextCore: Ps1CoreChoice): Record {
        setSelectedCore(context, romId, nextCore)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val existing = loadForCore(context, romId, nextCore)
        val rec = if (existing != null) {
            val renderer = if (nextCore == Ps1CoreChoice.SWANSTATION) defaultSwanRenderer(context) else existing.swanRenderer
            existing.copy(
                tuningVersion = TUNING_VERSION,
                enabled = true,
                manualDisabled = false,
                appliedCore = nextCore.id,
                maxSafeLevel = MAX_LEVEL,
                tvMaxLevel = MAX_TV_LEVEL,
                swanRenderer = renderer,
                swanFailed = false,
                swanLastReason = "",
                goodStreak = 0,
                badStreak = 0,
                changes = changesFor(context, nextCore, existing.qualityLevel, biosOk, existing.targetFps, renderer, existing.autoMode, existing.pins),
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
                targetFps = 0,
                swanRenderer = renderer,
                swanFailed = false,
                goodStreak = 0,
                badStreak = 0,
                changes = changesFor(context, nextCore, startLevel, biosOk, 0, renderer),
            )
        }
        saveForCore(context, romId, nextCore, rec)
        val sk = sessionKey(romId, nextCore)
        sessionSamples.remove(sk)
        sessionLastChangeMs.remove(sk)
        sessionLastWarningMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11: выбран ${nextCore.label} (ур.${rec.qualityLevel}/$MAX_LEVEL)")
        return rec
    }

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
            changes = changesFor(context, core, rec.qualityLevel, biosOk, rec.targetFps, "Software", rec.autoMode, rec.pins),
        )
        saveForCore(context, romId, core, updated)
        LibrarySystemDirs.appendLaunchLog(context, "DuckStation/Swan OpenGL: $reason -> авто-откат на Software HD")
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
        if (rec != null && rec.appliedPreset != null) return EnginePreset.fromId(rec.appliedPreset)
        return RetroDisplayController.getPreset(context)
    }

    fun effectiveQualityLevel(context: Context, romId: String?, tvStreaming: Boolean): Int {
        if (romId.isNullOrBlank()) return 3
        val rec = load(context, romId) ?: return 3
        return rec.qualityLevel.coerceIn(MIN_LEVEL, MAX_LEVEL)
    }

    fun effectiveShader(context: Context, romId: String?, tvStreaming: Boolean): RetroShaderMode {
        if (romId.isNullOrBlank()) return RetroDisplayController.getShader(context)
        val core = getSelectedCore(context, romId)
        return if (core == Ps1CoreChoice.SWANSTATION) {
            resolveSwan(context, romId, tvStreaming).shader
        } else {
            resolvePcsx(context, romId, tvStreaming).shader
        }
    }

    fun effectiveSwanRenderer(context: Context, romId: String?): String {
        if (DeviceTier.isLowEnd(context)) return "Software"
        if (romId.isNullOrBlank()) return "OpenGL"
        val rec = loadForCore(context, romId, Ps1CoreChoice.SWANSTATION) ?: return "OpenGL"
        if (rec.swanFailed) return "Software"
        return if (rec.swanRenderer == "Software") "Software" else "OpenGL"
    }

    fun evaluateWindow(
        context: Context,
        romId: String,
        measuredFps: Float,
        tvStreaming: Boolean,
        nowMs: Long,
        calibrationNote: String = "",
    ): StepDecision {
        val activeCore = effectiveCore(context, romId)
        val rec = loadForCore(context, romId, activeCore) ?: return StepDecision.None
        if (rec.manualDisabled || rec.locked) return StepDecision.None
        if (measuredFps < 15f || measuredFps > 75f) return StepDecision.None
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
            LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${activeCore.label}]: определена частота PAL 50Hz (медиана ${med.toInt()} fps)")
        }
        val effectiveTarget = if (target == 50) 50f else 60f
        // 60 FPS and clean audio are sacred: downgrade BEFORE crackle (<57 NTSC / <47.5 PAL),
        // upgrade ONLY with solid headroom (>=58.8 NTSC / >=49 PAL).
        val healthyFloor = effectiveTarget * 0.98f
        val badFloor = effectiveTarget * 0.95f

        Thermals.poll(context, FAST_WINDOW_MS)
        val overheated = (Thermals.cpu != Thermals.NONE && Thermals.cpu >= OVERHEAT_CPU_C) ||
            (Thermals.battery != Thermals.NONE && Thermals.battery >= OVERHEAT_BAT_C)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, MAX_LEVEL)
        val lastChange = sessionLastChangeMs.getOrPut(sk) { nowMs }
        val elapsedSinceChange = nowMs - lastChange

        val tag = if (tvStreaming) "ТВ-авто" else "Авто"
        val coreShort = if (activeCore == Ps1CoreChoice.SWANSTATION) {
            if (renderer == "Software") "Swan SW" else "Swan GL"
        } else "PCSX"
        val hz = if (target == 50) "PAL" else "NTSC"
        val noteSuffix = if (calibrationNote.isNotBlank()) " [$calibrationNote]" else ""

        fun isHeavyDiff(a: EffectiveSwan?, b: EffectiveSwan?): Boolean {
            if (a == null || b == null) return false
            return a.scale != b.scale || a.texFilter != b.texFilter || a.pgxp != b.pgxp ||
                a.msaa != b.msaa || a.trueColor != b.trueColor || a.chroma != b.chroma ||
                a.widescreen != b.widescreen
        }

        if (calibrationNote.isNotBlank()) {
            val ceilingTxt = if (rec.ceilingLevel >= 0) ", потолок=${rec.ceilingLevel}" else ""
            LibrarySystemDirs.appendLaunchLog(context, "Замер [$coreShort] $calibrationNote: ${measuredFps.toInt()} fps (мед=${med.toInt()}, ур.$cur/$MAX_LEVEL$ceilingTxt)")
        }

        // 1. FAST downgrade first (stop audio crackle immediately!).
        if (med < badFloor || overheated) {
            val newBad = rec.badStreak + 1
            val canDropAuto = cur > MIN_LEVEL && newBad >= DOWNGRADE_BAD_WINDOWS && elapsedSinceChange >= DOWNGRADE_COOLDOWN_MS
            if (canDropAuto) {
                val beforeSwan = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") resolveSwan(context, romId, tvStreaming) else null
                val nextLevel = cur - 1
                val newCeiling = if (overheated) {
                    rec.ceilingLevel
                } else if (rec.ceilingLevel < 0 || nextLevel < rec.ceilingLevel) {
                    nextLevel
                } else {
                    rec.ceilingLevel
                }
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    ceilingLevel = newCeiling,
                    changes = changesFor(context, activeCore, nextLevel, biosOk, target, renderer, rec.autoMode, rec.pins),
                )
                saveForCore(context, romId, activeCore, updated)
                sessionLastChangeMs[sk] = nowMs
                samples.clear()
                val afterSwan = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") resolveSwan(context, romId, tvStreaming) else null
                val heavyChanged = isHeavyDiff(beforeSwan, afterSwan)
                val effSh = afterSwan?.shader ?: if (activeCore == Ps1CoreChoice.SWANSTATION) resolveSwan(context, romId, tvStreaming).shader else resolvePcsx(context, romId, tvStreaming).shader
                val reason = if (overheated) "нагрев" else "просадка (${med.toInt()} fps)"
                val ceilTxt = if (newCeiling >= 0) ", потолок ур.$newCeiling" else ""
                val pinNote = if (rec.pins.isNotEmpty()) " (ручные правки сохранены)" else ""
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вниз $cur->$nextLevel ($reason, ${effSh.label}$ceilTxt)$pinNote$noteSuffix")
                return StepDecision.UpdateLive(
                    message = "$tag ($coreShort): $reason -> ур.$nextLevel/$MAX_LEVEL$pinNote",
                    level = nextLevel,
                    shader = effSh,
                    isDowngrade = true,
                    heavyChanged = heavyChanged,
                )
            }
            val allHeavyPinned = activeCore == Ps1CoreChoice.SWANSTATION &&
                (PIN_RES_SCALE in rec.pins || PIN_SHADER in rec.pins)
            val nothingLeftToLower = cur <= MIN_LEVEL || allHeavyPinned
            val lastWarn = sessionLastWarningMs[sk] ?: 0L
            if (nothingLeftToLower && rec.pins.isNotEmpty() && newBad >= DOWNGRADE_BAD_WINDOWS + 1 && nowMs - lastWarn >= WARNING_COOLDOWN_MS) {
                sessionLastWarningMs[sk] = nowMs
                saveForCore(context, romId, activeCore, rec.copy(targetFps = target, goodStreak = 0, badStreak = newBad))
                val msg = if (overheated) "Перегрев при ручных настройках — снизьте масштаб/шейдер"
                else "Не хватает до ${effectiveTarget.toInt()} fps (~${med.toInt()} fps) при ручных правках — снизьте масштаб/шейдер или нажмите Авто"
                LibrarySystemDirs.appendLaunchLog(context, "WARNING [$coreShort]: $msg")
                return StepDecision.Warning(msg)
            }
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target, goodStreak = 0, badStreak = newBad))
            return StepDecision.None
        }

        // 2. CAUTIOUS upgrade only with real headroom and NEVER past learned game ceiling!
        val ceilingCap = if (rec.ceilingLevel >= 0) rec.ceilingLevel.coerceIn(MIN_LEVEL, MAX_LEVEL) else MAX_LEVEL
        if (med >= healthyFloor && !overheated) {
            val newGood = rec.goodStreak + 1
            if (cur < ceilingCap && newGood >= UPGRADE_GOOD_WINDOWS && elapsedSinceChange >= UPGRADE_COOLDOWN_MS) {
                val beforeSwan = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") resolveSwan(context, romId, tvStreaming) else null
                val nextLevel = cur + 1
                val updated = rec.copy(
                    qualityLevel = nextLevel,
                    appliedCore = activeCore.id,
                    appliedPreset = presetForLevel(nextLevel).id,
                    targetFps = target,
                    goodStreak = 0,
                    badStreak = 0,
                    changes = changesFor(context, activeCore, nextLevel, biosOk, target, renderer, rec.autoMode, rec.pins),
                )
                saveForCore(context, romId, activeCore, updated)
                sessionLastChangeMs[sk] = nowMs
                samples.clear()
                val afterSwan = if (activeCore == Ps1CoreChoice.SWANSTATION && renderer != "Software") resolveSwan(context, romId, tvStreaming) else null
                val heavyChanged = isHeavyDiff(beforeSwan, afterSwan)
                val effSh = afterSwan?.shader ?: if (activeCore == Ps1CoreChoice.SWANSTATION) resolveSwan(context, romId, tvStreaming).shader else resolvePcsx(context, romId, tvStreaming).shader
                val extra = if (afterSwan != null) ", ${afterSwan.scale}× ${afterSwan.texFilter}" else ""
                LibrarySystemDirs.appendLaunchLog(context, "$tag [$coreShort]: вверх $cur->$nextLevel (мед=${med.toInt()} fps, $hz$extra, ${effSh.label})$noteSuffix")
                val msg = if (heavyChanged) "$tag ($coreShort): ур.$nextLevel/$MAX_LEVEL (${effSh.label}$extra, полностью применится при след. запуске)"
                else "$tag ($coreShort): ур.$nextLevel/$MAX_LEVEL (${effSh.label}$extra)"
                return StepDecision.UpdateLive(
                    message = msg,
                    level = nextLevel,
                    shader = effSh,
                    isDowngrade = false,
                    heavyChanged = heavyChanged,
                )
            }
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target, goodStreak = newGood, badStreak = 0))
            return StepDecision.None
        }

        if (target != rec.targetFps || rec.badStreak > 0) {
            saveForCore(context, romId, activeCore, rec.copy(targetFps = target, badStreak = 0))
        }
        return StepDecision.None
    }

    fun markManualOverride(context: Context, romId: String) {
        // Compatibility no-op; individual params are pinned via setOverride().
    }

    fun reset(context: Context, romId: String): Boolean {
        val core = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, core) ?: return false
        saveForCore(context, romId, core, null)
        val sk = sessionKey(romId, core)
        sessionSamples.remove(sk)
        sessionLastChangeMs.remove(sk)
        sessionLastWarningMs.remove(sk)
        LibrarySystemDirs.appendLaunchLog(context, "AutoTune v11 [${core.label}]: сброшен полностью для $romId")
        return true
    }

    fun shortLabel(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return "Авто"
        val rec = load(context, romId) ?: return "Авто"
        val hz = when (rec.targetFps) {
            50 -> " PAL"
            60 -> " NTSC"
            else -> ""
        }
        val pinTxt = if (rec.pins.isNotEmpty()) "+${rec.pins.size}р" else ""
        val lockTxt = if (rec.locked) " 🔒" else ""
        val ceilTxt = if (!rec.locked && rec.ceilingLevel >= 0) " ≤${rec.ceilingLevel}" else ""
        return "Авто ${rec.qualityLevel}/$MAX_LEVEL$lockTxt$ceilTxt$pinTxt$hz"
    }

    fun describe(context: Context, romId: String): String {
        val active = getSelectedCore(context, romId)
        val rec = loadForCore(context, romId, active) ?: return "Автоподстройка не запускалась"
        val extra = if (active == Ps1CoreChoice.SWANSTATION) " [${effectiveSwanRenderer(context, romId)}]" else ""
        val failNote = if (active == Ps1CoreChoice.SWANSTATION && rec.swanFailed && rec.swanLastReason.isNotBlank()) " [причина SW: ${rec.swanLastReason}]" else ""
        val modeNote = autoModeLabel(rec.autoMode)
        val pinNote = if (rec.pins.isNotEmpty()) " [закреплено: ${rec.pins.entries.joinToString(",") { "${it.key}=${it.value}" }}]" else ""
        val lockNote = if (rec.locked) " [🔒 ЗАМОРОЖЕНО]" else ""
        val ceilNote = if (rec.ceilingLevel >= 0) " [потолок: ур.${rec.ceilingLevel}]" else ""
        return "${rec.tierLabel}$extra · $modeNote [ур.${rec.qualityLevel}/$MAX_LEVEL]$lockNote$ceilNote: ${rec.changes.joinToString(", ")}$pinNote$failNote"
    }
}
